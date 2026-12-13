import 'layout_preview.dart';
import 'sharing.dart';

import 'dart:async';

import 'package:collection/collection.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'accounts.dart';
import 'preferences.dart';
import 'ui.dart';
import 'unsaved_changes.dart'
    if (dart.library.js_interop) 'unsaved_changes_web.dart';

class SettingsPage extends StatefulWidget {
  const SettingsPage({
    super.key,
    required this.store,
    required this.me,
    required this.profileSaved,
    this.active = true,
  });
  final bool active;
  final PreferencesStore store;
  final Json me;
  final void Function(Json user) profileSaved;
  @override
  State<SettingsPage> createState() => SettingsPageState();
}

class SettingsPageState extends State<SettingsPage> {
  static const equality = DeepCollectionEquality();
  late Json saved = copyJson(widget.store.saved);
  late Json draft = copyJson(saved);
  late final name = TextEditingController(
    text: widget.me['user']['display_name'] as String,
  );
  late final zone = TextEditingController(text: draft['timezone'] as String);
  final zoneFocus = FocusNode();
  late String savedName = name.text;
  List<Json> groups = [], layouts = [];
  List<String> savedShares = [], shares = [];
  bool extrasLoading = true, busy = false, conflict = false;
  bool sharingConflict = false;
  String? error, notice, extrasError;
  Json get user => widget.me['user'] as Json;
  bool get surfer => user['user_type'] == 'surfer';
  Json get options => widget.store.options;
  DashboardApi get api => widget.store.api;
  Json get data => draft['data_preferences'] as Json;
  bool get preferencesDirty => !equality.equals(draft, saved);
  bool get dirty =>
      preferencesDirty ||
      name.text.trim() != savedName ||
      !equality.equals(shares, savedShares);

  void update(VoidCallback change) {
    setState(change);
    setUnsavedChanges(dirty);
  }

  @override
  void initState() {
    super.initState();
    unawaited(loadExtras());
  }

  @override
  void dispose() {
    setUnsavedChanges(false);
    name.dispose();
    zone.dispose();
    zoneFocus.dispose();
    super.dispose();
  }

  Future<void> loadExtras({bool preserveDraft = false}) async {
    try {
      final results = await Future.wait([
        api.request('GET', '/layouts'),
        if (surfer) api.request('GET', '/sharing-defaults'),
        if (surfer) api.list('/groups').then((items) => {'items': items}),
      ]);
      if (!mounted) return;
      update(() {
        final keepShares =
            preserveDraft && !equality.equals(shares, savedShares);
        layouts = (results[0]['items'] as List).cast<Json>();
        if (surfer) {
          // A different revision is handled through explicit reload/review, never
          // silently joined to an older settings snapshot.
          if (results[1]['settings_revision'] != saved['revision']) {
            conflict = true;
          }
          savedShares = (results[1]['group_ids'] as List).cast<String>()
            ..sort();
          if (!keepShares) shares = [...savedShares];
          groups = (results[2]['items'] as List)
              .cast<Json>()
              .where(
                (entry) =>
                    entry['membership']['membership_status'] == 'approved',
              )
              .toList();
        }
        extrasLoading = false;
        extrasError = null;
      });
    } catch (failure) {
      if (mounted) {
        update(() {
          extrasError = accountError(failure);
          extrasLoading = false;
        });
      }
    }
  }

  Future<bool> confirmLeave() async {
    if (busy) return false;
    if (dirty &&
        !await confirm(
          context,
          'Discard unsaved changes?',
          'Your saved settings will stay in place. Discard this draft?',
        )) {
      return false;
    }
    if (!mounted) return false;
    cancel();
    return true;
  }

  void edit(VoidCallback change) {
    update(() {
      change();
      notice = null;
    });
    widget.store.preview(draft);
  }

  void cancel() {
    update(() {
      saved = copyJson(widget.store.saved);
      draft = copyJson(saved);
      zone.text = draft['timezone'] as String;
      name.text = savedName;
      shares = [...savedShares];
      error = null;
      notice = null;
      conflict = false;
      sharingConflict = false;
    });
    widget.store.clearPreview();
  }

  Future<void> run(
    Future<void> Function() action, {
    bool sharing = false,
  }) async {
    update(() {
      busy = true;
      error = null;
      notice = null;
    });
    try {
      await action();
    } catch (failure) {
      if (mounted) {
        update(() {
          error = accountError(failure);
          if (failure is ApiException && failure.code == 'SETTINGS_CONFLICT') {
            conflict = true;
            sharingConflict = sharing;
          }
        });
      }
    } finally {
      if (mounted) update(() => busy = false);
    }
  }

  Future<void> savePreferences([int? revision]) => run(() async {
    final result = await api.request('PATCH', '/settings', {
      'expected_revision': revision ?? saved['revision'],
      for (final key in ['theme', 'speed_unit', 'timezone', 'data_preferences'])
        key: draft[key],
    });
    if (!mounted) return;
    update(() {
      saved = copyJson(result['settings'] as Json);
      draft = copyJson(saved);
      conflict = false;
      notice = 'Display settings saved.';
    });
    widget.store.accept(result);
    await loadExtras(preserveDraft: true);
  });

  Future<void> reload() => run(() async {
    final result = await api.request('GET', '/settings');
    if (!mounted) return;
    update(() {
      saved = copyJson(result['settings'] as Json);
      draft = copyJson(saved);
      zone.text = draft['timezone'] as String;
      conflict = false;
    });
    widget.store.accept(result);
    await loadExtras();
  });
  Future<void> reviewAndRetry() async {
    Json latest;
    try {
      latest = await api.request('GET', '/settings');
    } catch (failure) {
      if (mounted) update(() => error = accountError(failure));
      return;
    }
    if (!mounted) return;
    final previous = latest['settings'] as Json;
    if (sharingConflict) {
      await reviewSharing(latest);
      return;
    }
    final agreed =
        await showDialog<bool>(
          context: context,
          builder: (context) => AlertDialog(
            title: const Text('Review settings conflict'),
            content: SizedBox(
              width: 560,
              child: SingleChildScrollView(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    const Text(
                      'Saving replaces the saved display settings with your draft. Group sharing defaults are kept.',
                    ),
                    for (final key in [
                      'theme',
                      'speed_unit',
                      'timezone',
                      'data_preferences',
                    ])
                      Padding(
                        padding: const EdgeInsets.only(top: 16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              {
                                'theme': 'Appearance',
                                'speed_unit': 'Speed unit',
                                'timezone': 'Timezone',
                                'data_preferences': 'Data defaults',
                              }[key]!,
                              style: Theme.of(context).textTheme.titleSmall,
                            ),
                            Text('Saved: ${describe(key, previous[key])}'),
                            Text('Your draft: ${describe(key, draft[key])}'),
                          ],
                        ),
                      ),
                  ],
                ),
              ),
            ),
            actions: [
              TextButton(
                onPressed: () => Navigator.pop(context, false),
                child: const Text('Keep editing'),
              ),
              FilledButton(
                onPressed: () => Navigator.pop(context, true),
                child: const Text('Save my draft'),
              ),
            ],
          ),
        ) ??
        false;
    if (agreed && mounted) await savePreferences(previous['revision'] as int);
  }

  String describe(String key, dynamic value) {
    if (key == 'theme') return value == 'dark' ? 'Dark B' : 'Light A';
    if (key == 'speed_unit') return options['speed_units'][value] as String;
    if (key != 'data_preferences') return '$value';
    final metrics = (value['default_metrics'] as List)
        .map((key) => options['metrics'][key]['label'])
        .join(', ');
    final precision = (value['precision_by_metric'] as Json).entries
        .map(
          (entry) =>
              '${options['metrics'][entry.key]['label']}: ${entry.value}',
        )
        .join(', ');
    final log = value['log_display'] as Json?;
    return '$metrics; ${value['recent_window_minutes']} minute window; decimals: $precision${log == null ? '' : '; columns: ${(log['visible_columns'] as List).map((key) => options['log_columns'][key]).join(', ')}; levels: ${(log['level_filters'] as List).join(', ')}; sort: ${options['log_columns'][log['sort_field']]} ${log['sort_direction']}; wrap: ${log['wrap_messages']}'}';
  }

  Future<void> reviewSharing(Json latest) async {
    try {
      final stored = await api.request('GET', '/sharing-defaults');
      if (!mounted) return;
      if (stored['settings_revision'] != latest['settings']['revision']) {
        update(
          () => error = 'Saved settings changed again. Review the latest version and retry.',
        );
        return;
      }
      String names(List ids) => ids.isEmpty
          ? 'Private to peers'
          : ids
                .map(
                  (id) =>
                      groups
                          .where((group) => group['group']['group_id'] == id)
                          .map((group) => group['group']['group_name'])
                          .firstOrNull ??
                      'Unavailable group',
                )
                .join(', ');
      if (await confirm(
        context,
        'Review sharing conflict',
        'Saved: ${names(stored['group_ids'] as List)}\nYour draft: ${names(shares)}\n\nReplace the saved defaults with your draft? Existing sessions are unchanged.',
      )) {
        await saveSharing(latest);
      }
    } catch (failure) {
      if (mounted) update(() => error = accountError(failure));
    }
  }

  Future<void> saveSharing([Json? latest]) => run(() async {
    final result = await api.request('PUT', '/sharing-defaults', {
      'group_ids': shares,
      'expected_settings_revision':
          latest?['settings']['revision'] ?? saved['revision'],
    });
    if (!mounted) return;
    final keepPreferences = preferencesDirty;
    final baseline = copyJson(latest?['settings'] as Json? ?? saved);
    final changedElsewhere = [
      'theme',
      'speed_unit',
      'timezone',
      'data_preferences',
    ].any((key) => !equality.equals(saved[key], baseline[key]));
    baseline['revision'] = result['settings_revision'];
    update(() {
      savedShares = (result['group_ids'] as List).cast<String>()..sort();
      shares = [...savedShares];
      if (!keepPreferences) {
        saved = baseline;
        draft = copyJson(saved);
        zone.text = draft['timezone'] as String;
      } else if (!changedElsewhere) {
        saved['revision'] = result['settings_revision'];
        draft['revision'] = result['settings_revision'];
      }
      notice = 'Sharing defaults saved.';
      conflict = keepPreferences && changedElsewhere;
      sharingConflict = false;
    });
    widget.store.accept({
      'settings': baseline,
      'options': options,
    }, keepPreview: keepPreferences);
  }, sharing: true);
  Future<void> saveProfile() => run(() async {
    final result = await api.request('PATCH', '/me', {
      'display_name': name.text.trim(),
    });
    if (!mounted) return;
    update(() {
      savedName = result['display_name'] as String;
      name.text = savedName;
      notice = 'Profile saved.';
    });
    widget.profileSaved(result);
  });
  Future<void> editLayout(Json layout) async {
    if (!await confirmLeave() || !mounted) return;
    await Navigator.push(
      context,
      MaterialPageRoute<void>(
        builder: (_) => LayoutPreviewPage(
          api: widget.store.api,
          preferences: widget.store,
          screenContext: layout['context'] as String,
          editing: true,
        ),
      ),
    );
    if (mounted) await loadExtras(preserveDraft: true);
  }

  Future<void> resetLayout(Json layout) async {
    if (!await confirm(
      context,
      'Reset saved layout?',
      'Replace ${layout['label']} with the default layout?',
    )) {
      return;
    }
    await run(() async {
      await api.request('POST', '/layouts/${layout['context']}/reset', {
        'expected_revision': layout['revision'],
      });
      final result = await api.request('GET', '/layouts');
      if (mounted) {
        update(() {
          layouts = (result['items'] as List).cast<Json>();
          notice = 'Layout reset.';
        });
      }
    });
  }

  Widget section(String title, List<Widget> children) => Card(
    child: Padding(
      padding: const EdgeInsets.all(20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text(title, style: Theme.of(context).textTheme.titleLarge),
          const SizedBox(height: 16),
          ...children,
        ],
      ),
    ),
  );
  Widget choose(
    String label,
    String value,
    Map<String, String> values,
    void Function(String) update,
  ) => Padding(
    padding: const EdgeInsets.only(bottom: 16),
    child: DropdownButtonFormField<String>(
      key: ValueKey('$label-$value'),
      initialValue: value,
      isExpanded: true,
      decoration: InputDecoration(labelText: label),
      items: values.entries
          .map(
            (entry) =>
                DropdownMenuItem(value: entry.key, child: Text(entry.value)),
          )
          .toList(),
      onChanged: busy ? null : (value) => edit(() => update(value!)),
    ),
  );

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !dirty && !busy,
    onPopInvokedWithResult: (didPop, _) async {
      if (!didPop) await confirmLeave();
    },
    child: ListView(
      key: const PageStorageKey('settings-scroll'),
      padding: const EdgeInsets.all(24),
      children: [
        Center(
          child: ConstrainedBox(
            constraints: const BoxConstraints(maxWidth: 900),
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.stretch,
              children: [
                Text(
                  'Settings',
                  style: Theme.of(context).textTheme.headlineLarge,
                ),
                const SizedBox(height: 12),
                if (error != null) ErrorNotice(error!),
                if (notice != null)
                  Padding(
                    padding: const EdgeInsets.all(12),
                    child: Text(notice!, semanticsLabel: notice),
                  ),
                if (conflict)
                  Card(
                    child: Padding(
                      padding: const EdgeInsets.all(16),
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Text(
                            'Saved settings changed. Your draft is still here.',
                          ),
                          Wrap(
                            spacing: 12,
                            children: [
                              TextButton(
                                onPressed: busy ? null : reload,
                                child: const Text('Reload saved version'),
                              ),
                              TextButton(
                                onPressed: busy ? null : reviewAndRetry,
                                child: const Text('Review and retry'),
                              ),
                            ],
                          ),
                        ],
                      ),
                    ),
                  ),
                section('Profile', [
                  Text('${widget.me['email']} · ${user['user_type']}'),
                  const Text('Email and account role are read-only.'),
                  TextField(
                    controller: name,
                    enabled: !busy,
                    maxLength: 80,
                    decoration: const InputDecoration(
                      labelText: 'Display name',
                    ),
                    onChanged: (_) => update(() {}),
                  ),
                  Align(
                    alignment: Alignment.centerLeft,
                    child: FilledButton(
                      onPressed: busy || name.text.trim() == savedName
                          ? null
                          : saveProfile,
                      child: const Text('Save profile'),
                    ),
                  ),
                ]),
                section('Appearance', [
                  choose('Theme', draft['theme'] as String, {
                    'light': 'Light A',
                    'dark': 'Dark B',
                  }, (value) => draft['theme'] = value),
                  const Text(
                    'Preview changes are temporary until you save display settings.',
                  ),
                ]),
                section('Data display', [
                  choose(
                    'Speed unit',
                    draft['speed_unit'] as String,
                    (options['speed_units'] as Json).cast<String, String>(),
                    (value) => draft['speed_unit'] = value,
                  ),
                  LayoutBuilder(
                    builder: (context, bounds) => RawAutocomplete<String>(
                      textEditingController: zone,
                      focusNode: zoneFocus,
                      optionsBuilder: (value) =>
                          (options['timezones'] as List).cast<String>().where(
                            (zone) => zone.toLowerCase().contains(
                              value.text.toLowerCase(),
                            ),
                          ),
                      onSelected: (value) =>
                          edit(() => draft['timezone'] = value),
                      fieldViewBuilder: (_, controller, focus, submit) =>
                          TextField(
                            controller: controller,
                            focusNode: focus,
                            enabled: !busy,
                            decoration: const InputDecoration(
                              labelText: 'Timezone',
                              helperText: 'Search for a city or UTC',
                            ),
                            onChanged: (value) =>
                                edit(() => draft['timezone'] = value.trim()),
                            onSubmitted: (_) => submit(),
                          ),
                      optionsViewBuilder: (_, select, items) => Align(
                        alignment: Alignment.topLeft,
                        child: Material(
                          elevation: 4,
                          child: SizedBox(
                            width: bounds.maxWidth,
                            height: 240,
                            child: ListView(
                              children: [
                                for (final item in items)
                                  ListTile(
                                    title: Text(item),
                                    onTap: () => select(item),
                                  ),
                              ],
                            ),
                          ),
                        ),
                      ),
                    ),
                  ),
                  const SizedBox(height: 16),
                  choose(
                    'Recent chart window',
                    '${data['recent_window_minutes']}',
                    {
                      for (final minutes in options['recent_windows'] as List)
                        '$minutes': '$minutes minutes',
                    },
                    (value) => data['recent_window_minutes'] = int.parse(value),
                  ),
                  const Text(
                    'Default visible metrics (selection order is display order)',
                  ),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    runSpacing: 8,
                    children: (options['metrics'] as Json).entries
                        .map(
                          (entry) => FilterChip(
                            label: Text(entry.value['label'] as String),
                            selected: (data['default_metrics'] as List)
                                .contains(entry.key),
                            onSelected: busy
                                ? null
                                : (selected) => edit(() {
                                    final keys =
                                        data['default_metrics'] as List;
                                    selected
                                        ? keys.add(entry.key)
                                        : keys.remove(entry.key);
                                  }),
                          ),
                        )
                        .toList(),
                  ),
                  const SizedBox(height: 16),
                  ExpansionTile(
                    title: const Text('Display precision'),
                    children: [
                      for (final entry in (options['metrics'] as Json).entries)
                        choose(
                          entry.value['label'] as String,
                          '${(data['precision_by_metric'] as Json)[entry.key] ?? 1}',
                          {for (var i = 0; i <= 3; i++) '$i': '$i decimals'},
                          (value) =>
                              (data['precision_by_metric'] as Json)[entry.key] =
                                  int.parse(value),
                        ),
                    ],
                  ),
                  if (user['user_type'] == 'admin') ...logPreferences(),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 12,
                    children: [
                      FilledButton(
                        onPressed: busy || !preferencesDirty
                            ? null
                            : () => savePreferences(),
                        child: const Text('Save display settings'),
                      ),
                      TextButton(
                        onPressed: busy ? null : cancel,
                        child: const Text('Cancel changes'),
                      ),
                    ],
                  ),
                ]),
                if (surfer)
                  section('Group sharing', [
                    const Text(
                      'Default group sharing for new sessions. Existing sessions keep their own sharing choices. An empty selection keeps new sessions private to peers. Coaches in your approved groups already have access.',
                    ),
                    if (extrasLoading) const LinearProgressIndicator(),
                    for (final group in groups)
                      CheckboxListTile(
                        contentPadding: EdgeInsets.zero,
                        title: Text(group['group']['group_name'] as String),
                        value: shares.contains(group['group']['group_id']),
                        onChanged: busy
                            ? null
                            : (selected) => update(() {
                                final id = group['group']['group_id'] as String;
                                selected! ? shares.add(id) : shares.remove(id);
                                shares.sort();
                              }),
                      ),
                    if (!extrasLoading && groups.isEmpty)
                      const Padding(
                        padding: EdgeInsets.symmetric(vertical: 16),
                        child: Text(
                          'Join an approved group to add sharing defaults.',
                        ),
                      ),
                    Align(
                      alignment: Alignment.centerLeft,
                      child: FilledButton(
                        onPressed:
                            busy ||
                                extrasLoading ||
                                extrasError != null ||
                                equality.equals(shares, savedShares)
                            ? null
                            : saveSharing,
                        child: const Text('Save sharing defaults'),
                      ),
                    ),
                    OutlinedButton.icon(
                      onPressed: busy
                          ? null
                          : () => Navigator.push(
                              context,
                              MaterialPageRoute<void>(
                                builder: (_) => OwnedSharingPage(
                                  api: api,
                                  timezone:
                                      widget.store.saved['timezone'] as String,
                                ),
                              ),
                            ),
                      icon: const Icon(Icons.share_outlined),
                      label: const Text('Manage session sharing'),
                    ),
                    BulkSharingPanel(
                      api: api,
                      groupIds: shares,
                      active: widget.active,
                      enabled: !extrasLoading && extrasError == null && !busy,
                    ),
                  ]),
                section('Saved layouts', [
                  Align(
                    alignment: Alignment.centerLeft,
                    child: TextButton.icon(
                      onPressed: busy
                          ? null
                          : () => loadExtras(preserveDraft: true),
                      icon: const Icon(Icons.refresh),
                      label: const Text('Refresh saved layouts'),
                    ),
                  ),
                  if (extrasLoading) const LinearProgressIndicator(),
                  if (extrasError != null)
                    ErrorNotice(extrasError!, retry: loadExtras),
                  for (final layout in layouts)
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: Text(layout['label'] as String),
                      subtitle: Text(
                        layout['revision'] == 0
                            ? 'Default layout'
                            : 'Saved layout',
                      ),
                      trailing: Row(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          TextButton(
                            onPressed: busy ? null : () => editLayout(layout),
                            child: const Text('Edit'),
                          ),
                          if (layout['revision'] != 0)
                            TextButton(
                              onPressed: busy
                                  ? null
                                  : () => resetLayout(layout),
                              child: const Text('Reset'),
                            ),
                        ],
                      ),
                    ),
                  const Text(
                    'Layouts are private to your account. Edit here or from the relevant screen.',
                  ),
                ]),
              ],
            ),
          ),
        ),
      ],
    ),
  );

  List<Widget> logPreferences() {
    final log = data['log_display'] as Json;
    final columns = options['log_columns'] as Json;
    return [
      const Divider(),
      Text(
        'Log display defaults',
        style: Theme.of(context).textTheme.titleMedium,
      ),
      Wrap(
        spacing: 8,
        children: columns.entries
            .map(
              (entry) => FilterChip(
                label: Text(entry.value as String),
                selected: (log['visible_columns'] as List).contains(entry.key),
                onSelected: busy
                    ? null
                    : (selected) => edit(() {
                        final list = log['visible_columns'] as List;
                        selected ? list.add(entry.key) : list.remove(entry.key);
                      }),
              ),
            )
            .toList(),
      ),
      const SizedBox(height: 16),
      const Text('Log levels'),
      Wrap(
        spacing: 8,
        children: (options['log_levels'] as List)
            .map(
              (level) => FilterChip(
                label: Text(level as String),
                selected: (log['level_filters'] as List).contains(level),
                onSelected: busy
                    ? null
                    : (selected) => edit(() {
                        final list = log['level_filters'] as List;
                        selected ? list.add(level) : list.remove(level);
                      }),
              ),
            )
            .toList(),
      ),
      const SizedBox(height: 16),
      choose(
        'Log sort field',
        log['sort_field'] as String,
        columns.cast<String, String>(),
        (value) => log['sort_field'] = value,
      ),
      choose('Log sort order', log['sort_direction'] as String, {
        'asc': 'Oldest first',
        'desc': 'Newest first',
      }, (value) => log['sort_direction'] = value),
      SwitchListTile(
        contentPadding: EdgeInsets.zero,
        title: const Text('Wrap log messages'),
        value: log['wrap_messages'] as bool,
        onChanged: busy
            ? null
            : (value) => edit(() => log['wrap_messages'] = value),
      ),
    ];
  }
}
