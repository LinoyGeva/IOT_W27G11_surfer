import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'preferences.dart';
import 'session_browser.dart';
import 'session_recording_status.dart';
import 'admin_session_groups.dart';
import 'ui.dart';
import 'live_view.dart';
import 'layout_preview.dart';
import 'history_view.dart';
import 'sharing.dart';

class SessionsPage extends StatefulWidget {
  const SessionsPage({
    super.key,
    required this.api,
    required this.role,
    required this.mode,
    required this.preferences,
    this.initialSession,
    this.active = true,
    this.openHistory,
  });
  final DashboardApi api;
  final String role, mode;
  final PreferencesStore preferences;
  final String? initialSession;
  final bool active;
  final ValueChanged<String>? openHistory;
  @override
  State<SessionsPage> createState() => _SessionsPageState();
}

class _SessionsPageState extends State<SessionsPage> {
  late final browser = SessionBrowser(
    widget.api,
    role: widget.role,
    mode: widget.mode,
  );
  StreamSubscription<void>? updates;
  List<String>? viewing;
  DateTime? playbackCursor;
  String get timezone => widget.preferences.saved['timezone'] as String;
  @override
  void initState() {
    super.initState();
    unawaited(browser.refresh(directId: widget.initialSession));
    updates = widget.api.changes.listen((_) {
      if (viewing == null && widget.active) {
        unawaited(browser.refresh(background: true));
      }
    }, onError: (_) {});
  }

  @override
  void didUpdateWidget(covariant SessionsPage old) {
    super.didUpdateWidget(old);
    if (old.initialSession != widget.initialSession &&
        widget.initialSession != null) {
      unawaited(browser.refresh(directId: widget.initialSession));
    } else if (!old.active && widget.active && viewing == null) {
      unawaited(browser.refresh());
    }
  }

  @override
  void dispose() {
    unawaited(updates?.cancel());
    browser.dispose();
    super.dispose();
  }

  Future<void> dates() async {
    final range = await showDateRangePicker(
      context: context,
      firstDate: DateTime(2000),
      lastDate: DateTime.now().add(const Duration(days: 365)),
      initialDateRange: browser.from == null
          ? null
          : DateTimeRange(
              start: DateTime.parse(browser.from!),
              end: DateTime.parse(browser.to!),
            ),
      helpText: 'Session start dates · UTC',
    );
    if (range == null || !mounted) return;
    browser.from = DateTime.utc(
      range.start.year,
      range.start.month,
      range.start.day,
    ).toIso8601String();
    browser.to = DateTime.utc(
      range.end.year,
      range.end.month,
      range.end.day,
      23,
      59,
      59,
      999,
    ).toIso8601String();
    await browser.refresh();
  }

  Future<void> rename(Json view) async {
    await showDialog<void>(
      context: context,
      builder: (_) => InputDialog(
        title: 'Rename session',
        label: 'Session name',
        maxLength: 80,
        initial: view['session']['display_name'] as String? ?? '',
        allowEmpty: true,
        description: 'Leave blank to use the surfer and start time.',
        save: (name) async {
          await widget.api.request('PATCH', '/sessions/${sessionId(view)}', {
            'display_name': name.isEmpty ? null : name,
          });
        },
      ),
    );
    if (mounted) await browser.refresh();
  }

  Future<void> copyLink(Json view) async {
    final link = Uri.base.replace(
      queryParameters: {'screen': widget.mode, 'session': sessionId(view)},
      fragment: '',
    );
    try {
      await Clipboard.setData(ClipboardData(text: link.toString()));
      if (mounted) {
        ScaffoldMessenger.of(
          context,
        ).showSnackBar(const SnackBar(content: Text('Session link copied.')));
      }
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(content: Text('Unable to copy the link.')),
        );
      }
    }
  }

  Widget filter(
    String label,
    String? value,
    List<DropdownMenuItem<String>> items,
    ValueChanged<String?> change,
  ) => SizedBox(
    width: 260,
    child: DropdownButtonFormField<String>(
      key: ValueKey('$label-$value'),
      initialValue: value ?? '',
      isExpanded: true,
      decoration: InputDecoration(
        labelText: label,
        border: const OutlineInputBorder(),
      ),
      items: items,
      onChanged: browser.loading ? null : change,
    ),
  );
  List<Widget> badges(Json view) => [
    for (final g in view['matching_groups'] as List)
      Chip(label: Text(g['group_name'] as String)),
  ];
  Widget time(String label, dynamic value) => Text(
    '$label: ${value == null ? '—' : formatTime(value as String, timezone)}',
  );

  Widget card(Json view) {
    final session = view['session'] as Json;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            CheckboxListTile(
              contentPadding: EdgeInsets.zero,
              controlAffinity: ListTileControlAffinity.leading,
              title: Text(sessionTitle(view)),
              subtitle: Text(view['owner']['display_name'] as String),
              value: browser.selected.containsKey(sessionId(view)),
              onChanged: browser.loading ? null : (_) => browser.toggle(view),
            ),
            time('Started', session['started_at']),
            if (sessionTimeNotice(session) != null)
              Text(sessionTimeNotice(session)!),
            time('Ended', session['ended_at']),
            if (widget.mode == 'live') ...[
              Text(
                '${recordingStateLabel(session)} · uploads: ${view['upload_health'] == 'never' ? 'none received' : view['upload_health']}',
              ),
              time('Last accepted upload', session['last_received_at']),
            ],
            Wrap(spacing: 6, runSpacing: 4, children: badges(view)),
            Align(
              alignment: Alignment.centerRight,
              child: TextButton(
                onPressed: browser.loading ? null : () => browser.inspect(view),
                child: const Text('Details'),
              ),
            ),
          ],
        ),
      ),
    );
  }

  Widget details(Json view) => Card(
    child: Padding(
      padding: const EdgeInsets.all(20),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            children: [
              Expanded(
                child: Text(
                  'Session details',
                  style: Theme.of(context).textTheme.titleLarge,
                ),
              ),
              IconButton(
                tooltip: 'Close details',
                onPressed: () => setState(() => browser.detail = null),
                icon: const Icon(Icons.close),
              ),
            ],
          ),
          SelectableText(
            sessionTitle(view),
            style: Theme.of(context).textTheme.titleMedium,
          ),
          Text('Surfer: ${view['owner']['display_name']}'),
          time('Started', view['session']['started_at']),
          if (sessionTimeNotice(view['session'] as Json) != null)
            Text(sessionTimeNotice(view['session'] as Json)!),
          time('Ended', view['session']['ended_at']),
          SelectableText('Session ID: ${sessionId(view)}'),
          Wrap(spacing: 6, children: badges(view)),
          Wrap(
            spacing: 8,
            children: [
              OutlinedButton.icon(
                onPressed: () => copyLink(view),
                icon: const Icon(Icons.link),
                label: const Text('Copy session link'),
              ),
              if (view['capabilities']['can_rename'] == true)
                OutlinedButton.icon(
                  onPressed: browser.loading
                      ? null
                      : () async {
                          if (await editSessionSharing(
                                context,
                                widget.api,
                                sessionId(view),
                              ) &&
                              mounted) {
                            await browser.refresh();
                          }
                        },
                  icon: const Icon(Icons.share_outlined),
                  label: const Text('Group sharing'),
                ),
              if (view['capabilities']['can_rename'] == true)
                OutlinedButton.icon(
                  onPressed: browser.loading ? null : () => rename(view),
                  icon: const Icon(Icons.edit_outlined),
                  label: const Text('Rename session'),
                ),
            ],
          ),
        ],
      ),
    ),
  );

  @override
  Widget build(BuildContext context) {
    if (viewing != null) {
      if (widget.mode == 'history') {
        return HistoryView(
          api: widget.api,
          ids: viewing!,
          preferences: widget.preferences,
          active: widget.active,
          initialCursor: playbackCursor,
          selectionChanged: (ids) {
            browser.selected.removeWhere((id, _) => !ids.contains(id));
            browser.sessions = [];
            browser.detail = null;
          },
          changeSelection: (cursor) {
            setState(() {
              viewing = null;
              playbackCursor = cursor;
            });
            unawaited(browser.refresh());
          },
        );
      }
      return LiveView(
        api: widget.api,
        ids: viewing!,
        preferences: widget.preferences,
        active: widget.active,
        selectionChanged: (ids) {
          browser.selected.removeWhere((id, _) => !ids.contains(id));
          browser.sessions = [];
          browser.detail = null;
        },
        changeSelection: () {
          setState(() => viewing = null);
          unawaited(browser.refresh());
        },
        openHistory: widget.openHistory ?? (_) {},
      );
    }
    return ListenableBuilder(
      listenable: browser,
      builder: (_, _) => ListView(
        padding: const EdgeInsets.all(20),
        children: [
          Wrap(
            alignment: WrapAlignment.spaceBetween,
            crossAxisAlignment: WrapCrossAlignment.center,
            spacing: 16,
            runSpacing: 8,
            children: [
              Text(
                widget.mode == 'live' ? 'Live sessions' : 'Session history',
                style: Theme.of(context).textTheme.headlineMedium,
              ),
              if (widget.mode == 'history')
                OutlinedButton.icon(
                  onPressed: () => Navigator.push(
                    context,
                    MaterialPageRoute<void>(
                      builder: (_) => LayoutPreviewPage(
                        api: widget.api,
                        preferences: widget.preferences,
                        screenContext: browser.selected.length > 1
                            ? 'telemetry_history_multi'
                            : 'telemetry_history_single',
                        editing: true,
                      ),
                    ),
                  ),
                  icon: const Icon(Icons.dashboard_customize_outlined),
                  label: const Text('Edit screen'),
                ),
              OutlinedButton.icon(
                onPressed: browser.loading ? null : browser.refresh,
                icon: const Icon(Icons.refresh),
                label: const Text('Refresh sessions'),
              ),
            ],
          ),
          const SizedBox(height: 8),
          Text(
            widget.mode == 'live'
                ? 'Open recordings stay open when connectivity is lost. Upload activity is separate from sensor freshness.'
                : 'Browse ended sessions. Session times use your saved timezone.',
          ),
          const SizedBox(height: 16),
          if (widget.role == 'surfer') ...[
            Wrap(
              spacing: 8,
              children: [
                for (final entry in {
                  'own': 'My sessions',
                  'shared': 'Shared with me',
                }.entries)
                  ChoiceChip(
                    label: Text(entry.value),
                    selected: browser.scope == entry.key,
                    onSelected: browser.loading
                        ? null
                        : (_) {
                            browser.scope = entry.key;
                            browser.groupId = null;
                            browser.surferId = null;
                            unawaited(browser.refresh());
                          },
                  ),
              ],
            ),
            const SizedBox(height: 16),
          ],
          Wrap(
            spacing: 12,
            runSpacing: 12,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              if (widget.role != 'surfer' || browser.scope == 'shared')
                filter(
                  'Group',
                  browser.groupId,
                  [
                    DropdownMenuItem(
                      value: '',
                      child: Text(
                        widget.role == 'admin' ? 'All groups' : 'All my groups',
                      ),
                    ),
                    for (final g in browser.groups)
                      DropdownMenuItem(
                        value: g['group_id'] as String,
                        child: Text(g['group_name'] as String),
                      ),
                  ],
                  (value) {
                    browser.groupId = value == '' ? null : value;
                    browser.surferId = null;
                    unawaited(browser.refresh());
                  },
                ),
              if (widget.role != 'surfer' || browser.scope == 'shared')
                filter(
                  'Surfer',
                  browser.surferId,
                  [
                    DropdownMenuItem(
                      value: '',
                      child: Text(
                        widget.role == 'admin'
                            ? 'All surfers'
                            : 'All authorized surfers',
                      ),
                    ),
                    for (final s in browser.surfers)
                      DropdownMenuItem(
                        value: s['user']['user_id'] as String,
                        child: Text(s['user']['display_name'] as String),
                      ),
                  ],
                  (value) {
                    browser.surferId = value == '' ? null : value;
                    unawaited(browser.refresh());
                  },
                ),
              OutlinedButton.icon(
                onPressed: browser.loading ? null : dates,
                icon: const Icon(Icons.date_range),
                label: Text(
                  browser.from == null
                      ? 'Start dates (UTC)'
                      : '${browser.from!.substring(0, 10)} – ${browser.to!.substring(0, 10)}',
                ),
              ),
              if (browser.from != null)
                TextButton(
                  onPressed: browser.loading
                      ? null
                      : () {
                          browser.from = null;
                          browser.to = null;
                          unawaited(browser.refresh());
                        },
                  child: const Text('Clear dates'),
                ),
              if (widget.mode == 'live')
                FilterChip(
                  label: const Text('Receiving recent uploads'),
                  selected: browser.recent,
                  onSelected: browser.loading
                      ? null
                      : (value) {
                          browser.recent = value;
                          unawaited(browser.refresh());
                        },
                ),
            ],
          ),
          const SizedBox(height: 16),
          Text(
            'Selected ${browser.selected.length}/4',
            style: Theme.of(context).textTheme.titleMedium,
          ),
          if (browser.selected.isEmpty)
            const Text(
              'Choose one session per surfer. Selections stay when you change filters.',
            ),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              for (final view in browser.selected.values)
                InputChip(
                  label: Text(
                    '${view['owner']['display_name']} · ${sessionTitle(view)}',
                  ),
                  onPressed: browser.loading
                      ? null
                      : () => browser.inspect(view),
                  onDeleted: browser.loading
                      ? null
                      : () => browser.toggle(view),
                ),
            ],
          ),
          Align(
            alignment: Alignment.centerLeft,
            child: FilledButton.icon(
              onPressed: browser.selected.isEmpty || browser.loading
                  ? null
                  : () => setState(
                      () => viewing = browser.selected.keys.toList(),
                    ),
              icon: const Icon(Icons.open_in_new),
              label: const Text('Open view'),
            ),
          ),
          if (browser.notice != null)
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 12),
              child: Semantics(liveRegion: true, child: Text(browser.notice!)),
            ),
          if (browser.error != null)
            ErrorNotice(browser.error!, retry: browser.refresh),
          if (browser.loading)
            const Padding(
              padding: EdgeInsets.all(16),
              child: LinearProgressIndicator(),
            ),
          if (browser.detail != null) details(browser.detail!),
          if (!browser.loading &&
              browser.error == null &&
              browser.sessions.isEmpty)
            Padding(
              padding: const EdgeInsets.all(24),
              child: Text(
                browser.cursor == null ? 'No sessions match these filters.' : 'No matches in this page. Continue to check older sessions.',
              ),
            ),
          if (widget.role == 'admin' &&
              browser.error == null &&
              !browser.loading)
            AdminSessionGroups(
              groups: browser.groups,
              surfers: browser.surfers,
              sessions: browser.sessions,
              groupId: browser.groupId,
              surferId: browser.surferId,
              sessionCard: card,
            )
          else
            for (final view in browser.sessions) card(view),
          if (browser.cursor != null && !browser.loading)
            Center(
              child: OutlinedButton(
                onPressed: browser.paging ? null : browser.more,
                child: Text(browser.paging ? 'Loading…' : 'Load more sessions'),
              ),
            ),
        ],
      ),
    );
  }
}
