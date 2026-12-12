import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'fullscreen.dart';
import 'live_store.dart';
import 'preferences.dart';
import 'telemetry_chart.dart';
import 'telemetry_values.dart';
import 'ui.dart';

class LiveView extends StatefulWidget {
  const LiveView({
    super.key,
    required this.api,
    required this.ids,
    required this.preferences,
    required this.changeSelection,
    required this.openHistory,
    this.active = true,
    this.selectionChanged,
  });
  final DashboardApi api;
  final List<String> ids;
  final PreferencesStore preferences;
  final VoidCallback changeSelection;
  final ValueChanged<String> openHistory;
  final bool active;
  final ValueChanged<List<String>>? selectionChanged;
  @override
  State<LiveView> createState() => _LiveViewState();
}

class _LiveViewState extends State<LiveView> {
  late final store = LiveStore(
    widget.api,
    widget.ids,
    windowMinutes:
        widget.preferences.saved['data_preferences']['recent_window_minutes']
            as int? ??
        5,
  );
  late String focus = widget.ids.first;
  bool split = false, savingWindow = false;
  String? preferenceError;
  static const palette = [
    Color(0xFF147AAB),
    Color(0xFFD66A13),
    Color(0xFF238A58),
    Color(0xFF925DCE),
  ];
  late final colors = {
    for (var i = 0; i < widget.ids.length; i++)
      widget.ids[i]: palette[i % palette.length],
  };
  Json get definitions => widget.preferences.options['metrics'] as Json;
  String get timezone => widget.preferences.saved['timezone'] as String;
  @override
  void initState() {
    super.initState();
    store.addListener(syncSelection);
    if (widget.active) store.start();
  }

  late List<String> reportedIds = [...widget.ids];
  void syncSelection() {
    if (reportedIds.length == store.ids.length &&
        reportedIds.every(store.ids.contains)) {
      return;
    }
    reportedIds = [...store.ids];
    widget.selectionChanged?.call(reportedIds);
  }

  @override
  void didUpdateWidget(covariant LiveView old) {
    super.didUpdateWidget(old);
    if (old.active != widget.active) {
      if (widget.active) {
        store.start();
      } else {
        store.stop();
      }
    }
  }

  @override
  void dispose() {
    store.removeListener(syncSelection);
    store.dispose();
    super.dispose();
  }

  Future<void> saveWindow(int minutes) async {
    setState(() {
      savingWindow = true;
      preferenceError = null;
    });
    try {
      final saved = widget.preferences.saved;
      final response = await widget.api.request('PATCH', '/settings', {
        'expected_revision': saved['revision'],
        'data_preferences': {
          ...saved['data_preferences'] as Json,
          'recent_window_minutes': minutes,
        },
      });
      if (!mounted) return;
      widget.preferences.accept(response);
    } on ApiException catch (failure) {
      if (mounted) {
        setState(
          () => preferenceError = failure.status == 409
              ? 'Settings changed elsewhere. Your window is temporary; review Settings before saving it.'
              : 'Window preference was not saved. Your temporary choice is still active.',
        );
      }
    } finally {
      if (mounted) setState(() => savingWindow = false);
    }
  }

  Future<void> fullscreen() async {
    try {
      await toggleFullscreen();
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('Full screen is unavailable in this browser.'),
          ),
        );
      }
    }
  }

  String id(Json item) => item['metadata']['session']['session_id'] as String;
  String name(Json item) => item['metadata']['owner']['display_name'] as String;
  Widget panel(String title, List<Widget> children) => Card(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(title, style: Theme.of(context).textTheme.titleLarge),
          const SizedBox(height: 12),
          ...children,
        ],
      ),
    ),
  );
  Json reading(Json item, String metric) =>
      item['latest']['metrics'][metric] as Json;
  String state(Json item, String stream) => freshness(
    item['latest']['streams'][stream] as Json,
    store.display!['stream_policy'][stream] as Json,
    store.cursor,
  );

  Widget metrics(Json item) => LayoutBuilder(
    builder: (context, bounds) {
      final width = bounds.maxWidth >= 700
          ? (bounds.maxWidth - 36) / 4
          : (bounds.maxWidth - 12) / 2;
      return Wrap(
        spacing: 12,
        runSpacing: 12,
        children: [
          for (final key in ['speed', 'heart_rate', 'heel', 'trim'])
            SizedBox(
              width: width,
              child: Card(
                child: Padding(
                  padding: const EdgeInsets.all(12),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(definitions[key]['label'] as String),
                      Text(
                        '${formattedReading(reading(item, key), key, widget.preferences)} ${displayUnit(key, definitions[key] as Json, widget.preferences)}',
                        style: Theme.of(context).textTheme.headlineSmall,
                      ),
                      Text(availabilityLabel(reading(item, key))),
                      Text(state(item, definitions[key]['stream'] as String)),
                    ],
                  ),
                ),
              ),
            ),
        ],
      );
    },
  );
  Widget status(Json item) => panel('Data status', [
    for (final stream in ['atlas', 'heart_rate', 'motion'])
      Padding(
        padding: const EdgeInsets.symmetric(vertical: 6),
        child: Builder(
          builder: (context) {
            final info = item['latest']['streams'][stream] as Json;
            final observed = info['observed_at'] as String?;
            final age = observed == null
                ? null
                : store.cursor
                          .difference(DateTime.parse(observed))
                          .inMilliseconds /
                      1000;
            return Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Text(
                  '${{'atlas': 'Board', 'heart_rate': 'Heart rate', 'motion': 'Motion'}[stream]} · ${state(item, stream)}${age == null ? '' : ' · ${age < 0 ? 0 : age.toStringAsFixed(1)} s old'}',
                ),
                Text(
                  observed == null
                      ? 'Never received'
                      : formatTime(observed, timezone),
                ),
                if (stream == 'motion' && info['source_timestamp_ns'] != null)
                  Text(
                    'Source: ${info['source_timestamp_ns']} ns · ${info['source_clock'] ?? 'unspecified clock'}',
                  ),
              ],
            );
          },
        ),
      ),
  ]);
  Widget motion(Json item) => panel('Motion values', [
    const Text('Raw axes; each missing vector stays missing.'),
    SingleChildScrollView(
      scrollDirection: Axis.horizontal,
      child: DataTable(
        columns: const [
          DataColumn(label: Text('Vector')),
          DataColumn(label: Text('X')),
          DataColumn(label: Text('Y')),
          DataColumn(label: Text('Z')),
          DataColumn(label: Text('Unit')),
        ],
        rows: [
          for (final vector in ['acc', 'gyro', 'mag'])
            DataRow(
              cells: [
                DataCell(Text(vector)),
                for (final axis in ['x', 'y', 'z'])
                  DataCell(
                    Text(
                      formattedReading(
                        reading(item, '${vector}_$axis'),
                        '${vector}_$axis',
                        widget.preferences,
                      ),
                    ),
                  ),
                DataCell(
                  Text(definitions['${vector}_x']['storage_unit'] as String),
                ),
              ],
            ),
        ],
      ),
    ),
  ]);
  Widget chart(List<Json> items) {
    final available = {
      for (final item in items)
        if (store.displayCharts[id(item)] != null)
          id(item): store.displayCharts[id(item)]!,
    };
    final rawAngle = store.metric == 'heel' || store.metric == 'trim';
    return panel(
      '${definitions[store.metric]['label']}${rawAngle ? ' · raw degrees' : ''}',
      [
        if (available.isNotEmpty)
          TelemetryChart(
            series: available,
            colors: colors,
            metric: store.metric,
            speedUnit: widget.preferences.speedUnit,
            unit: displayUnit(
              store.metric,
              definitions[store.metric] as Json,
              widget.preferences,
            ),
            names: {for (final item in items) id(item): name(item)},
          ),
        if (available.isEmpty && store.loading) const LinearProgressIndicator(),
        for (final item in items)
          if (!available.containsKey(id(item)) &&
              store.chartErrors[id(item)] != null)
            ErrorNotice(
              '${name(item)}: ${store.chartErrors[id(item)]}',
              retry: () => store.refresh(force: true),
            ),
      ],
    );
  }

  Widget values(List<Json> items) {
    final defaults =
        (widget.preferences.saved['data_preferences']['default_metrics']
                as List)
            .cast<String>();
    return panel('Recorded values', [
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: DataTable(
          columns: [
            const DataColumn(label: Text('Metric')),
            for (final item in items) DataColumn(label: Text(name(item))),
          ],
          rows: [
            for (final key in defaults)
              DataRow(
                cells: [
                  DataCell(
                    Text(
                      '${definitions[key]['label']} (${displayUnit(key, definitions[key] as Json, widget.preferences)})',
                    ),
                  ),
                  for (final item in items)
                    DataCell(
                      Column(
                        mainAxisAlignment: MainAxisAlignment.center,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            formattedReading(
                              reading(item, key),
                              key,
                              widget.preferences,
                            ),
                          ),
                          Text(
                            reading(item, key)['availability'] == 'available'
                                ? state(
                                    item,
                                    definitions[key]['stream'] as String,
                                  )
                                : availabilityLabel(reading(item, key)),
                            style: Theme.of(context).textTheme.labelSmall,
                          ),
                        ],
                      ),
                    ),
                ],
              ),
          ],
        ),
      ),
    ]);
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: store,
    builder: (_, _) {
      final display = store.display;
      final items = display == null
          ? <Json>[]
          : (display['items'] as List).cast<Json>();
      final live = items.where((item) => item['latest'] != null).toList();
      if (!live.any((item) => id(item) == focus) && live.isNotEmpty) {
        focus = id(live.first);
      }
      final focused = live.where((item) => id(item) == focus).firstOrNull;
      return LayoutBuilder(
        builder: (context, bounds) {
          final narrow = bounds.maxWidth < 768;
          final shown = narrow
              ? live.where((item) => id(item) == focus).toList()
              : live;
          return ListView(
            padding: const EdgeInsets.all(20),
            children: [
              Wrap(
                spacing: 12,
                runSpacing: 8,
                crossAxisAlignment: WrapCrossAlignment.center,
                children: [
                  Text(
                    'Live telemetry',
                    style: Theme.of(context).textTheme.headlineMedium,
                  ),
                  OutlinedButton.icon(
                    onPressed: widget.changeSelection,
                    icon: const Icon(Icons.arrow_back),
                    label: const Text('Change selection'),
                  ),
                  OutlinedButton.icon(
                    onPressed: fullscreen,
                    icon: const Icon(Icons.fullscreen),
                    label: const Text('Full screen'),
                  ),
                  const Tooltip(
                    message: 'Layout customization is not available yet.',
                    child: OutlinedButton(
                      onPressed: null,
                      child: Text('Edit screen'),
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 12),
              Text(
                'Transport: ${store.transport} · ${store.loading
                    ? 'Catching up…'
                    : store.current
                    ? 'Window synchronized'
                    : 'Window not current'}',
              ),
              if (store.notice != null) Text(store.notice!),
              if (store.error != null)
                ErrorNotice(
                  store.error!,
                  retry: () => store.refresh(force: true),
                ),
              if (store.ids.isEmpty)
                const Text(
                  'No accessible sessions remain. Change selection to continue.',
                ),
              if (display == null && store.loading)
                const Padding(
                  padding: EdgeInsets.all(24),
                  child: LinearProgressIndicator(),
                ),
              if (display != null)
                Text(
                  '${store.frozen ? 'Frozen at' : 'Last synchronized'}: ${formatTime(display['as_of'] as String, timezone)}',
                ),
              const SizedBox(height: 12),
              Wrap(
                spacing: 12,
                runSpacing: 12,
                crossAxisAlignment: WrapCrossAlignment.center,
                children: [
                  FilledButton.icon(
                    onPressed: display == null || store.loading
                        ? null
                        : store.frozen
                        ? () => store.resume()
                        : store.freeze,
                    icon: Icon(store.frozen ? Icons.play_arrow : Icons.pause),
                    label: Text(store.frozen ? 'Back to live' : 'Freeze view'),
                  ),
                  SizedBox(
                    width: 150,
                    child: DropdownButtonFormField<int>(
                      key: ValueKey(store.windowMinutes),
                      initialValue: store.windowMinutes,
                      isExpanded: true,
                      decoration: const InputDecoration(
                        labelText: 'Chart window',
                      ),
                      items: [
                        for (final n in [1, 5, 15])
                          DropdownMenuItem(value: n, child: Text('$n minutes')),
                      ],
                      onChanged: store.frozen || savingWindow
                          ? null
                          : (value) {
                              if (value != null) {
                                unawaited(store.configure(minutes: value));
                                unawaited(saveWindow(value));
                              }
                            },
                    ),
                  ),
                  SizedBox(
                    width: 230,
                    child: DropdownButtonFormField<String>(
                      initialValue: store.metric,
                      isExpanded: true,
                      decoration: const InputDecoration(
                        labelText: 'Chart metric',
                      ),
                      items: [
                        for (final entry in definitions.entries)
                          DropdownMenuItem(
                            value: entry.key,
                            child: Text(entry.value['label'] as String),
                          ),
                      ],
                      onChanged: store.frozen
                          ? null
                          : (value) {
                              if (value != null) {
                                unawaited(store.configure(chartMetric: value));
                              }
                            },
                    ),
                  ),
                  if (!narrow && live.length > 1) ...[
                    ChoiceChip(
                      label: const Text('Compare'),
                      selected: !split,
                      onSelected: (_) => setState(() => split = false),
                    ),
                    ChoiceChip(
                      label: const Text('Split'),
                      selected: split,
                      onSelected: (_) => setState(() => split = true),
                    ),
                  ],
                ],
              ),
              if (preferenceError != null) ErrorNotice(preferenceError!),
              const SizedBox(height: 12),
              if (live.length > 1)
                Wrap(
                  spacing: 8,
                  runSpacing: 4,
                  children: [
                    for (final item in live)
                      ChoiceChip(
                        label: Text('Focus ${name(item)}'),
                        selected: focus == id(item),
                        onSelected: (_) => setState(() => focus = id(item)),
                      ),
                  ],
                ),
              for (final item
                  in (store.snapshot?['items'] as List? ?? []).cast<Json>())
                if (item['latest'] == null)
                  panel('${name(item)} · session ended', [
                    const Text('Open the recorded session in History.'),
                    OutlinedButton(
                      onPressed: () => widget.openHistory(id(item)),
                      child: const Text('Open history'),
                    ),
                  ]),
              if (focused != null && (!split || narrow)) ...[
                Text(
                  name(focused),
                  style: Theme.of(context).textTheme.titleLarge,
                ),
                metrics(focused),
                chart(shown),
                values(shown),
                status(focused),
                motion(focused),
              ],
              if (split && !narrow)
                Wrap(
                  spacing: 12,
                  runSpacing: 12,
                  children: [
                    for (final item in live)
                      SizedBox(
                        width: bounds.maxWidth >= 1200
                            ? (bounds.maxWidth - 52) / 2
                            : bounds.maxWidth - 40,
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.start,
                          children: [
                            Text(
                              name(item),
                              style: Theme.of(context).textTheme.titleLarge,
                            ),
                            metrics(item),
                            chart([item]),
                            status(item),
                          ],
                        ),
                      ),
                  ],
                ),
            ],
          );
        },
      );
    },
  );
}
