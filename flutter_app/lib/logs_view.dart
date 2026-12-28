import 'dart:async';
import 'dart:convert';
import 'dart:math' as math;

import 'package:material_ui/material_ui.dart';
import 'package:flutter/foundation.dart' show listEquals;

import 'api.dart';
import 'format_time.dart';
import 'layout_surface.dart';
import 'logs_store.dart';
import 'playback_time.dart';
import 'preferences.dart';
import 'telemetry_status.dart';

class LogsPage extends StatefulWidget {
  const LogsPage({
    super.key,
    required this.api,
    required this.preferences,
    required this.live,
    this.active = true,
  });
  final DashboardApi api;
  final PreferencesStore preferences;
  final bool live, active;
  @override
  State<LogsPage> createState() => _LogsPageState();
}

class _LogsPageState extends State<LogsPage> {
  Json get defaults =>
      widget.preferences.saved['data_preferences']['log_display'] as Json;
  late final store = LogsStore(
    widget.api,
    live: widget.live,
    defaults: defaults,
  );
  final producer = TextEditingController(),
      event = TextEditingController(),
      message = TextEditingController(),
      session = TextEditingController();
  late final from = TextEditingController(
        text: store.filters['from'] as String? ?? '',
      ),
      to = TextEditingController(text: store.filters['to'] as String? ?? '');
  final surface = GlobalKey<LayoutSurfaceState>();
  late List<String> levels = List<String>.from(
    defaults['level_filters'] as List,
  );
  String component = '', scope = 'all', basis = 'occurred_at';
  String? formError;
  String get timezone => widget.preferences.saved['timezone'] as String;
  @override
  void initState() {
    super.initState();
    if (widget.active) store.start();
  }

  @override
  void didUpdateWidget(covariant LogsPage old) {
    super.didUpdateWidget(old);
    if (old.active != widget.active) {
      if (widget.active) {
        store.start();
        unawaited(surface.currentState?.load());
      } else {
        store.stop();
      }
    }
  }

  @override
  void dispose() {
    store.dispose();
    for (final controller in [producer, event, message, session, from, to]) {
      controller.dispose();
    }
    super.dispose();
  }

  Future<void> apply() async {
    try {
      final filters = <String, dynamic>{
        'levels': [...levels]..sort(),
        'session_scope': scope,
        if (producer.text.trim().isNotEmpty)
          'producer_id': producer.text.trim(),
        if (event.text.trim().isNotEmpty) 'event_code': event.text.trim(),
        if (message.text.trim().isNotEmpty) 'message': message.text.trim(),
        if (component.isNotEmpty) 'component': component,
        if (scope == 'session') 'session_id': session.text.trim(),
      };
      if (!widget.live) {
        final a = parsePlaybackTime(from.text, timezone),
            b = parsePlaybackTime(to.text, timezone);
        if (a.isAfter(b)) {
          throw const FormatException('From must not follow To.');
        }
        filters.addAll({
          'time_basis': basis,
          'from': a.toIso8601String(),
          'to': b.toIso8601String(),
        });
      }
      setState(() => formError = null);
      await store.apply(filters);
    } on FormatException catch (failure) {
      setState(() => formError = failure.message);
    }
  }

  Future<void> clear() async {
    setState(() {
      for (final controller in [producer, event, message, session]) {
        controller.clear();
      }
      component = '';
      scope = 'all';
      basis = 'occurred_at';
      levels = List<String>.from(defaults['level_filters'] as List);
      if (!widget.live) {
        final now = DateTime.now().toUtc();
        from.text = now.subtract(const Duration(days: 1)).toIso8601String();
        to.text = now.toIso8601String();
      }
    });
    await apply();
  }

  Widget field(
    String label,
    TextEditingController text, {
    double width = 240,
  }) => SizedBox(
    width: width,
    child: TextField(
      controller: text,
      decoration: InputDecoration(
        labelText: label,
        border: const OutlineInputBorder(),
      ),
      onSubmitted: (_) => unawaited(apply()),
    ),
  );
  Widget choose(
    String label,
    String value,
    Map<String, String> choices,
    ValueChanged<String> change,
  ) => SizedBox(
    width: 220,
    child: DropdownButtonFormField<String>(
      key: ValueKey('$label-$value'),
      initialValue: value,
      isExpanded: true,
      decoration: InputDecoration(
        labelText: label,
        border: const OutlineInputBorder(),
      ),
      items: [
        for (final entry in choices.entries)
          DropdownMenuItem(value: entry.key, child: Text(entry.value)),
      ],
      onChanged: (value) {
        if (value != null) setState(() => change(value));
      },
    ),
  );
  Widget render(BuildContext context, Json definition) {
    final config = definition['settings'] as Json;
    if (definition['type'] == 'log_details') {
      final log = store.selected;
      return Card(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Text(
                config['title'] as String,
                style: Theme.of(context).textTheme.titleLarge,
              ),
              const SizedBox(height: 12),
              if (log == null)
                const Text('Select a log to view its details.')
              else ...[
                SelectableText(
                  '${log['level']} · ${log['component']} · ${log['producer_id']}',
                ),
                SelectableText(
                  'Occurred: ${formatTime(log['occurred_at'] as String, timezone)}\nUploaded: ${formatTime(log['uploaded_at'] as String, timezone)}',
                ),
                SelectableText(
                  'Event: ${log['event_code']}\nSession: ${log['session_id'] ?? 'Without session'}\nLog ID: ${log['log_id']}',
                ),
                const SizedBox(height: 12),
                SelectableText(log['message'] as String),
                const SizedBox(height: 12),
                const Text('Context'),
                SelectableText(
                  const JsonEncoder.withIndent('  ').convert(log['context']),
                ),
                if (log['stack_trace'] != null) ...[
                  const SizedBox(height: 12),
                  const Text('Stack trace'),
                  SelectableText(log['stack_trace'] as String),
                ],
              ],
            ],
          ),
        ),
      );
    }
    return LogTable(
      key: ValueKey(definition['widget_id']),
      title: config['title'] as String,
      rows: store.rows,
      selected: store.selected?['log_id'] as String?,
      configuration: config,
      columns: widget.preferences.options['log_columns'] as Json,
      timezone: timezone,
      queryKey: '${jsonEncode(store.filters)}:${store.viewVersion}',
      select: store.select,
    );
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: store,
    builder: (_, _) => ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Wrap(
          spacing: 12,
          runSpacing: 8,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            Text(
              widget.live ? 'Live Logs' : 'Historical Logs',
              style: Theme.of(context).textTheme.headlineMedium,
            ),
            if (widget.live) ...[
              FilledButton.icon(
                onPressed: !store.current || store.loading
                    ? null
                    : store.paused
                    ? store.resume
                    : store.pause,
                icon: Icon(store.paused ? Icons.play_arrow : Icons.pause),
                label: Text(store.paused ? 'Resume updates' : 'Pause updates'),
              ),
              OutlinedButton(
                onPressed: store.loading ? null : store.reloadLatest,
                child: const Text('Reload latest 100'),
              ),
            ] else
              OutlinedButton.icon(
                onPressed: store.loading ? null : store.search,
                icon: const Icon(Icons.refresh),
                label: const Text('Refresh results'),
              ),
          ],
        ),
        const Padding(
          padding: EdgeInsets.symmetric(vertical: 8),
          child: Text(
            'Shows saved application events. Controller diagnostic logs are not uploaded yet. Use Historical Logs to choose earlier dates.',
          ),
        ),
        TelemetryStatus(
          transport: store.transport,
          busy: store.loading && store.rows.isEmpty,
          error: formError ?? store.error,
          retry: widget.live ? store.refresh : store.search,
        ),
        SizedBox(
          height: 24,
          child: Text(
            store.paused
                ? 'Paused · ${store.pendingCount} new matching logs'
                : store.loading
                ? 'Recovering matching logs…'
                : store.current
                ? '${store.rows.length} loaded · ${widget.live ? 'Logs synchronized' : 'Search results'}'
                : 'Logs are not synchronized',
            maxLines: 1,
            overflow: TextOverflow.ellipsis,
          ),
        ),
        const Text(
          'Occurrence and upload times are separate. Silence alone does not indicate a controller disconnection.',
        ),
        ExpansionTile(
          title: const Text('Filters'),
          initiallyExpanded: true,
          children: [
            Padding(
              padding: const EdgeInsets.symmetric(vertical: 12),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  Wrap(
                    spacing: 12,
                    runSpacing: 12,
                    children: [
                      field('Producer', producer),
                      choose('Component', component, {
                        '': 'All components',
                        ...(store.options['components'] as Json? ?? {})
                            .cast<String, String>(),
                      }, (value) => component = value),
                      field('Event code', event),
                      field('Message contains', message),
                      choose('Session scope', scope, {
                        'all': 'All logs',
                        'session': 'One session',
                        'none': 'Without session',
                      }, (value) => scope = value),
                      if (scope == 'session')
                        field('Session UUID', session, width: 320),
                      if (!widget.live) ...[
                        choose('Time basis', basis, {
                          'occurred_at': 'Occurred',
                          'uploaded_at': 'Uploaded',
                        }, (value) => basis = value),
                        field('From · $timezone', from, width: 300),
                        field('To · $timezone', to, width: 300),
                      ],
                    ],
                  ),
                  if (!widget.live)
                    const Padding(
                      padding: EdgeInsets.only(top: 8),
                      child: Text(
                        'Full date/time: YYYY-MM-DD HH:mm:ss in your timezone, or ISO time with Z/UTC offset.',
                      ),
                    ),
                  Wrap(
                    spacing: 8,
                    children: [
                      for (final level
                          in widget.preferences.options['log_levels'] as List)
                        FilterChip(
                          label: Text(level as String),
                          selected: levels.contains(level),
                          onSelected: (value) => setState(() {
                            value ? levels.add(level) : levels.remove(level);
                          }),
                        ),
                    ],
                  ),
                  Wrap(
                    spacing: 8,
                    children: [
                      FilledButton(
                        onPressed: store.loading ? null : apply,
                        child: const Text('Apply filters'),
                      ),
                      TextButton(
                        onPressed: store.loading ? null : clear,
                        child: const Text('Clear filters'),
                      ),
                    ],
                  ),
                ],
              ),
            ),
          ],
        ),
        const SizedBox(height: 12),
        LayoutSurface(
          key: surface,
          api: widget.api,
          screenContext: widget.live ? 'admin_logs_live' : 'admin_logs_history',
          preferences: widget.preferences,
          render: render,
        ),
        if (!widget.live)
          Padding(
            padding: const EdgeInsets.only(top: 12),
            child: Wrap(
              spacing: 8,
              children: [
                OutlinedButton(
                  onPressed: store.loading ? null : store.search,
                  child: const Text('First page'),
                ),
                FilledButton(
                  onPressed: store.loading || store.nextCursor == null
                      ? null
                      : store.nextPage,
                  child: const Text('Next page'),
                ),
              ],
            ),
          ),
      ],
    ),
  );
}

class LogTable extends StatefulWidget {
  const LogTable({
    super.key,
    required this.title,
    required this.rows,
    required this.selected,
    required this.configuration,
    required this.columns,
    required this.timezone,
    required this.queryKey,
    required this.select,
  });
  final String title, timezone, queryKey;
  final String? selected;
  final List<Json> rows;
  final Json configuration, columns;
  final ValueChanged<Json> select;
  @override
  State<LogTable> createState() => _LogTableState();
}

class _LogTableState extends State<LogTable> {
  final vertical = ScrollController(), horizontal = ScrollController();
  late List<Json> shown = [...widget.rows];
  bool held = false;
  @override
  void didUpdateWidget(covariant LogTable old) {
    super.didUpdateWidget(old);
    if (widget.queryKey != old.queryKey) {
      shown = [...widget.rows];
      held = false;
      if (vertical.hasClients) vertical.jumpTo(0);
    } else if (!listEquals(
      widget.rows.map((row) => row['log_id']).toList(),
      old.rows.map((row) => row['log_id']).toList(),
    )) {
      if (held || vertical.hasClients && vertical.offset > 0.5) {
        held = true;
      } else {
        shown = [...widget.rows];
      }
    }
  }

  @override
  void dispose() {
    vertical.dispose();
    horizontal.dispose();
    super.dispose();
  }

  String value(Json row, String column) {
    final raw = row[column];
    if (raw == null) return column == 'session_id' ? 'Without session' : '—';
    return ['occurred_at', 'uploaded_at'].contains(column)
        ? formatTime(raw as String, widget.timezone)
        : '$raw';
  }

  @override
  Widget build(BuildContext context) {
    final config = widget.configuration,
        columns = (config['visible_columns'] as List).cast<String>(),
        levels = (config['level_filters'] as List).cast<String>();
    final records = shown
        .where((row) => levels.contains(row['level']))
        .toList();
    final sort = config['sort_field'] as String;
    records.sort((a, b) {
      final compared = ['occurred_at', 'uploaded_at'].contains(sort)
          ? DateTime.parse(a[sort] as String)
                .compareTo(DateTime.parse(b[sort] as String))
          : '${a[sort] ?? ''}'.compareTo('${b[sort] ?? ''}');
      final result = compared == 0
          ? (a['log_id'] as String).compareTo(b['log_id'] as String)
          : compared;
      return config['sort_direction'] == 'asc' ? result : -result;
    });
    final widths = {
      for (final column in columns)
        column: column == 'message'
            ? 360.0
            : column == 'session_id'
            ? 280.0
            : ['occurred_at', 'uploaded_at'].contains(column)
            ? 210.0
            : 160.0,
    };
    final wrap = config['wrap_messages'] as bool;
    Widget cell(String text, String column, {bool header = false}) => SizedBox(
      width: widths[column],
      child: Padding(
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 6),
        child: Tooltip(
          message: text,
          child: Text(
            text,
            maxLines: header || !wrap || column != 'message' ? 1 : 5,
            overflow: TextOverflow.ellipsis,
            style: header
                ? Theme.of(context).textTheme.labelLarge
                : column == 'level'
                ? TextStyle(
                    fontWeight: FontWeight.bold,
                    color: text == 'ERROR'
                        ? Theme.of(context).colorScheme.error
                        : null,
                  )
                : null,
          ),
        ),
      ),
    );
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(widget.title, style: Theme.of(context).textTheme.titleLarge),
            SizedBox(
              height: 40,
              child: Row(
                children: [
                  Expanded(
                    child: Text(
                      '${records.length} rows · sort applies to loaded rows${held ? ' · updated rows available' : ''}',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                  SizedBox(
                    width: 115,
                    child: held
                        ? TextButton(
                            onPressed: () => setState(() {
                              shown = [...widget.rows];
                              held = false;
                              if (vertical.hasClients) vertical.jumpTo(0);
                            }),
                            child: const Text('Show latest'),
                          )
                        : null,
                  ),
                ],
              ),
            ),
            SizedBox(
              height: 300,
              child: LayoutBuilder(
                builder: (context, bounds) => SingleChildScrollView(
                  controller: horizontal,
                  scrollDirection: Axis.horizontal,
                  child: SizedBox(
                    width: math.max(
                      bounds.maxWidth,
                      widths.values.fold<double>(0, (a, b) => a + b),
                    ),
                    child: Column(
                      children: [
                        SizedBox(
                          height: 36,
                          child: Row(
                            children: [
                              for (final column in columns)
                                cell(
                                  widget.columns[column] as String,
                                  column,
                                  header: true,
                                ),
                            ],
                          ),
                        ),
                        Expanded(
                          child: records.isEmpty
                              ? const Center(
                                  child: Text(
                                    'No logs match this table’s filters.',
                                  ),
                                )
                              : ListView.builder(
                                  controller: vertical,
                                  itemExtent: wrap ? 132 : 52,
                                  itemCount: records.length,
                                  itemBuilder: (context, index) {
                                    final row = records[index];
                                    return Material(
                                      key: ValueKey('log-row-${row['log_id']}'),
                                      color: row['log_id'] == widget.selected
                                          ? Theme.of(context)
                                                .colorScheme
                                                .secondaryContainer
                                          : Colors.transparent,
                                      child: InkWell(
                                        onTap: () => widget.select(row),
                                        child: Row(
                                          crossAxisAlignment:
                                              CrossAxisAlignment.start,
                                          children: [
                                            for (final column in columns)
                                              cell(value(row, column), column),
                                          ],
                                        ),
                                      ),
                                    );
                                  },
                                ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}
