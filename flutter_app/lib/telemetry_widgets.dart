import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'preferences.dart';
import 'session_browser.dart';
import 'telemetry_chart.dart';
import 'telemetry_values.dart';
import 'ui.dart';

/// Shared telemetry widgets use a single snapshot and cursor supplied by the view.
class TelemetryWidgets {
  TelemetryWidgets({
    required this.context,
    required this.preferences,
    required this.snapshot,
    required this.cursor,
    required this.charts,
    required this.chartErrors,
    required this.colors,
    required this.bound,
    required this.chartKey,
    required this.retry,
    this.loading = false,
    this.frozen = false,
    this.split = false,
    this.history = false,
  });
  final BuildContext context;
  final PreferencesStore preferences;
  final Json snapshot;
  final DateTime cursor;
  final Map<String, Json> charts;
  final Map<String, String> chartErrors;
  final Map<String, Color> colors;
  final List<Json> Function(String) bound;
  final String Function(String, String, int) chartKey;
  final Future<void> Function() retry;
  final bool loading, frozen, split, history;
  Json get definitions => preferences.options['metrics'] as Json;
  String get timezone => preferences.saved['timezone'] as String;
  String id(Json item) => item['metadata']['session']['session_id'] as String;
  String name(Json item) => item['metadata']['owner']['display_name'] as String;
  Json reading(Json item, String metric) =>
      item['latest']['metrics'][metric] as Json;
  String state(Json item, String stream) => freshness(
    item['latest']['streams'][stream] as Json,
    snapshot['stream_policy'][stream] as Json,
    cursor,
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
        if (charts[chartKey(id(item), metric, minutes)] != null)
          id(item): charts[chartKey(id(item), metric, minutes)]!,
    };
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        if (data.isNotEmpty)
          TelemetryChart(
            series: data,
            colors: colors,
            metric: metric,
            speedUnit: config['unit'] as String? ?? preferences.speedUnit,
            unit: displayUnit(
              metric,
              definitions[metric] as Json,
              preferences,
              unit: config['unit'] as String?,
            ),
            legend: config['legend'] as bool,
            cursor: history ? cursor : null,
            names: {for (final item in selected) id(item): name(item)},
          ),
        for (final item in selected)
          if (chartErrors[chartKey(id(item), metric, minutes)] != null &&
              !data.containsKey(id(item)))
            ErrorNotice(
              '${name(item)}: ${chartErrors[chartKey(id(item), metric, minutes)]}',
              retry: () => retry(),
            ),
        if (data.isEmpty && frozen)
          const Text(
            'This chart is not in the frozen window. Back to live to load it.',
          ),
        if (data.isEmpty && !frozen && loading) const LinearProgressIndicator(),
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
          '${formattedReading(reading(item, key), key, preferences, precision: config['precision'] as int, unit: config['unit'] as String?)} ${displayUnit(key, metric, preferences, unit: config['unit'] as String?)}',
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
            '${history ? 'Full recorded range' : '${config['window_minutes']} minute window'}${config['unit'] == null ? '' : ' · widget unit override'}',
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
      final unverified =
          item['metadata']['session']['time_quality'] == 'device_unverified';
      return panel(title, [
        Text(name(item)),
        if (sessionTimeNotice(item['metadata']['session'] as Json) != null)
          Text(sessionTimeNotice(item['metadata']['session'] as Json)!),
        for (final stream in ['atlas', 'heart_rate', 'motion'])
          Padding(
            padding: const EdgeInsets.symmetric(vertical: 6),
            child: Builder(
              builder: (_) {
                final info = item['latest']['streams'][stream] as Json,
                    observed = info['observed_at'] as String?;
                final age = observed == null
                    ? null
                    : cursor
                              .difference(DateTime.parse(observed))
                              .inMilliseconds /
                          1000;
                return Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      '$stream · ${unverified && observed != null ? 'time unverified' : state(item, stream)}${age == null || unverified ? '' : ' · ${age < 0 ? 0 : age.toStringAsFixed(1)} s old'}',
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
                            preferences,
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
                      '${definitions[key]['label']} (${displayUnit(key as String, definitions[key] as Json, preferences)})',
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
                              preferences,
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
}
