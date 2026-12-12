import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'fullscreen.dart';
import 'layout_surface.dart';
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
  final ValueChanged<List<String>>? selectionChanged;
  final bool active;
  @override
  State<LiveView> createState() => _LiveViewState();
}

class _LiveViewState extends State<LiveView> {
  late final store = LiveStore(widget.api, widget.ids)..chartRequests = [];
  final surface = GlobalKey<LayoutSurfaceState>();
  late String focus = widget.ids.first;
  bool split = false;
  Json? layout;
  late List<String> reportedIds = [...widget.ids];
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
  List<Json> get items => (store.display?['items'] as List? ?? [])
      .cast<Json>()
      .where((item) => item['latest'] != null)
      .toList();
  String id(Json item) => item['metadata']['session']['session_id'] as String;
  String name(Json item) => item['metadata']['owner']['display_name'] as String;
  @override
  void initState() {
    super.initState();
    store.addListener(syncSelection);
    if (widget.active) store.start();
  }

  void syncSelection() {
    if (reportedIds.length == store.ids.length &&
        reportedIds.every(store.ids.contains)) {
      return;
    }
    reportedIds = [...store.ids];
    widget.selectionChanged?.call(reportedIds);
    updateCharts();
  }

  @override
  void didUpdateWidget(covariant LiveView old) {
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
    store.removeListener(syncSelection);
    store.dispose();
    super.dispose();
  }

  List<String> sourceIds(String source) {
    if (source == 'selection') return [...store.ids];
    if (source == 'focus') return store.ids.contains(focus) ? [focus] : [];
    final slot = int.parse(source.substring(5)) - 1;
    return slot < widget.ids.length && store.ids.contains(widget.ids[slot])
        ? [widget.ids[slot]]
        : [];
  }

  List<Json> bound(String source) {
    final ids = sourceIds(source);
    return items.where((item) => ids.contains(id(item))).toList();
  }

  void updateCharts() {
    if (layout == null) return;
    unawaited(
      store.setCharts([
        for (final definition in (layout!['widgets'] as List).cast<Json>())
          if (definition['type'] == 'time_chart')
            {
              'metric': definition['settings']['metric'],
              'minutes': definition['settings']['window_minutes'],
              'ids': sourceIds(definition['settings']['source'] as String),
            },
      ]),
    );
  }

  Future<void> changeSelection() async {
    if (await surface.currentState!.confirmLeave()) widget.changeSelection();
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

  Json reading(Json item, String metric) =>
      item['latest']['metrics'][metric] as Json;
  String state(Json item, String stream) => freshness(
    item['latest']['streams'][stream] as Json,
    store.display!['stream_policy'][stream] as Json,
    store.cursor,
  );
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
  Widget chart(Json config, List<Json> selected) {
    final metric = config['metric'] as String,
        minutes = config['window_minutes'] as int;
    final data = {
      for (final item in selected)
        if (store.displayCharts[LiveStore.chartKey(
              id(item),
              metric,
              minutes,
            )] !=
            null)
          id(item): store
              .displayCharts[LiveStore.chartKey(id(item), metric, minutes)]!,
    };
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (data.isNotEmpty)
          TelemetryChart(
            series: data,
            colors: colors,
            metric: metric,
            speedUnit:
                config['unit'] as String? ?? widget.preferences.speedUnit,
            unit: displayUnit(
              metric,
              definitions[metric] as Json,
              widget.preferences,
              unit: config['unit'] as String?,
            ),
            legend: config['legend'] as bool,
            names: {for (final item in selected) id(item): name(item)},
          ),
        for (final item in selected)
          if (store.chartErrors[LiveStore.chartKey(
                    id(item),
                    metric,
                    minutes,
                  )] !=
                  null &&
              !data.containsKey(id(item)))
            ErrorNotice(
              '${name(item)}: ${store.chartErrors[LiveStore.chartKey(id(item), metric, minutes)]}',
              retry: () => store.refresh(force: true),
            ),
        if (data.isEmpty && store.frozen)
          const Text(
            'This chart is not in the frozen window. Back to live to load it.',
          ),
        if (data.isEmpty && !store.frozen && store.loading)
          const LinearProgressIndicator(),
      ],
    );
  }

  Widget render(BuildContext context, Json definition) {
    final type = definition['type'] as String,
        config = definition['settings'] as Json,
        title = config['title'] as String;
    if (type == 'map_placeholder') {
      return panel(title, [
        const SizedBox(
          height: 100,
          child: Center(child: Text('Map — future feature.')),
        ),
      ]);
    }
    final selected = bound(config['source'] as String);
    if (selected.isEmpty) return panel(title, [const Text('Select a surfer')]);
    final item = selected.first;
    if (type == 'metric_card') {
      final key = config['metric'] as String, metric = definitions[key] as Json;
      return panel(title, [
        Text(name(item)),
        Text(
          '${formattedReading(reading(item, key), key, widget.preferences, precision: config['precision'] as int, unit: config['unit'] as String?)} ${displayUnit(key, metric, widget.preferences, unit: config['unit'] as String?)}',
          style: Theme.of(context).textTheme.headlineSmall,
        ),
        if (config['unit'] != null) const Text('Widget unit override'),
        Text(availabilityLabel(reading(item, key))),
        Text(state(item, metric['stream'] as String)),
      ]);
    }
    if (type == 'time_chart') {
      return panel(
        '$title${config['metric'] == 'heel' || config['metric'] == 'trim' ? ' · raw degrees' : ''}',
        [
          Text(
            '${config['window_minutes']} minute window${config['unit'] == null ? '' : ' · widget unit override'}',
          ),
          if (split &&
              selected.length > 1 &&
              MediaQuery.sizeOf(context).width >= 768)
            LayoutBuilder(
              builder: (context, bounds) => Wrap(
                spacing: 12,
                runSpacing: 12,
                children: [
                  for (final source in selected)
                    SizedBox(
                      width: bounds.maxWidth >= 600
                          ? (bounds.maxWidth - 12) / 2
                          : bounds.maxWidth,
                      child: chart(config, [source]),
                    ),
                ],
              ),
            )
          else
            chart(config, selected),
        ],
      );
    }
    if (type == 'data_status') {
      return panel(title, [
        Text(name(item)),
        for (final stream in ['atlas', 'heart_rate', 'motion'])
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: Builder(
              builder: (_) {
                final info = item['latest']['streams'][stream] as Json,
                    observed = info['observed_at'] as String?;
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
                      '$stream · ${state(item, stream)}${age == null ? '' : ' · ${age < 0 ? 0 : age.toStringAsFixed(1)} s old'}',
                    ),
                    Text(
                      observed == null
                          ? 'Never received'
                          : formatTime(observed, timezone),
                    ),
                    if (stream == 'motion' &&
                        info['source_timestamp_ns'] != null)
                      Text(
                        'Source: ${info['source_timestamp_ns']} ns · ${info['source_clock'] ?? 'unspecified clock'}',
                      ),
                  ],
                );
              },
            ),
          ),
      ]);
    }
    if (type == 'motion_values') {
      return panel(title, [
        Text(name(item)),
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
                      Text(
                        definitions['${vector}_x']['storage_unit'] as String,
                      ),
                    ),
                  ],
                ),
            ],
          ),
        ),
      ]);
    }
    return panel(title, [
      SingleChildScrollView(
        scrollDirection: Axis.horizontal,
        child: DataTable(
          columns: [
            const DataColumn(label: Text('Metric')),
            for (final source in selected)
              DataColumn(label: Text(name(source))),
          ],
          rows: [
            for (final key in config['metrics'] as List)
              DataRow(
                cells: [
                  DataCell(
                    Text(
                      '${definitions[key]['label']} (${displayUnit(key as String, definitions[key] as Json, widget.preferences)})',
                    ),
                  ),
                  for (final source in selected)
                    DataCell(
                      Column(
                        mainAxisAlignment: MainAxisAlignment.center,
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text(
                            formattedReading(
                              reading(source, key),
                              key,
                              widget.preferences,
                            ),
                          ),
                          Text(
                            reading(source, key)['availability'] == 'available'
                                ? state(
                                    source,
                                    definitions[key]['stream'] as String,
                                  )
                                : availabilityLabel(reading(source, key)),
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
    builder: (_, _) => ListView(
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
              onPressed: changeSelection,
              icon: const Icon(Icons.arrow_back),
              label: const Text('Change selection'),
            ),
            OutlinedButton.icon(
              onPressed: fullscreen,
              icon: const Icon(Icons.fullscreen),
              label: const Text('Full screen'),
            ),
            FilledButton.icon(
              onPressed: store.display == null || store.loading
                  ? null
                  : store.frozen
                  ? () => store.resume()
                  : store.freeze,
              icon: Icon(store.frozen ? Icons.play_arrow : Icons.pause),
              label: Text(store.frozen ? 'Back to live' : 'Freeze view'),
            ),
            if (MediaQuery.sizeOf(context).width >= 768 &&
                items.length > 1) ...[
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
        const SizedBox(height: 12),
        Text(
          'Transport: ${store.transport} · ${store.loading
              ? 'Catching up…'
              : store.current
              ? 'Data synchronized'
              : 'Data not current'}',
        ),
        if (store.notice != null) Text(store.notice!),
        if (store.error != null)
          ErrorNotice(store.error!, retry: () => store.refresh(force: true)),
        if (store.ids.isEmpty)
          const Text(
            'No accessible sessions remain. Change selection to continue.',
          ),
        if (store.display != null)
          Text(
            '${store.frozen ? 'Frozen at' : 'Last synchronized'}: ${formatTime(store.display!['as_of'] as String, timezone)}',
          ),
        if (items.length > 1)
          Wrap(
            spacing: 8,
            runSpacing: 4,
            children: [
              for (final item in items)
                ChoiceChip(
                  label: Text('Focus ${name(item)}'),
                  selected: focus == id(item),
                  onSelected: (_) {
                    setState(() => focus = id(item));
                    updateCharts();
                  },
                ),
            ],
          ),
        for (final item
            in (store.snapshot?['items'] as List? ?? []).cast<Json>())
          if (item['latest'] == null)
            panel('${name(item)} · session ended', [
              const Text('Open the recorded session in History.'),
              OutlinedButton(
                onPressed: () async {
                  if (await surface.currentState!.confirmLeave()) {
                    widget.openHistory(id(item));
                  }
                },
                child: const Text('Open history'),
              ),
            ]),
        const SizedBox(height: 12),
        LayoutSurface(
          key: surface,
          api: widget.api,
          screenContext: widget.ids.length == 1
              ? 'telemetry_live_single'
              : 'telemetry_live_multi',
          preferences: widget.preferences,
          render: render,
          onDocument: (document) {
            layout = document;
            updateCharts();
          },
        ),
      ],
    ),
  );
}
