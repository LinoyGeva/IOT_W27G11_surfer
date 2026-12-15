import 'dart:math';

import 'api.dart';
import 'preferences.dart';

String breakpoint(double width) => width >= 1200
    ? 'wide'
    : width >= 768
    ? 'medium'
    : 'narrow';
String widgetId() =>
    'w_${DateTime.now().microsecondsSinceEpoch}_${Random.secure().nextInt(0x7fffffff).toRadixString(16)}';
bool overlaps(Json a, Json b) =>
    a['x'] < b['x'] + b['w'] &&
    a['x'] + a['w'] > b['x'] &&
    a['y'] < b['y'] + b['h'] &&
    a['y'] + a['h'] > b['y'];

List<Json> arrangement(Json document, Json catalog, String size) {
  final saved = document['arrangements'][size] as List?;
  if (saved != null) {
    return saved.map((cell) => copyJson(cell as Json)).toList();
  }
  final columns = catalog['breakpoints'][size]['columns'] as int;
  final widgets = (document['widgets'] as List).cast<Json>();
  final wide =
      [...(document['arrangements']['wide'] as List? ?? []).cast<Json>()]
        ..sort((a, b) {
          final y = (a['y'] as int).compareTo(b['y'] as int);
          if (y != 0) return y;
          final x = (a['x'] as int).compareTo(b['x'] as int);
          return x != 0
              ? x
              : (a['widget_id'] as String).compareTo(b['widget_id'] as String);
        });
  final order = {for (var i = 0; i < wide.length; i++) wide[i]['widget_id']: i};
  final sorted = [...widgets]
    ..sort(
      (a, b) => (order[a['widget_id']] ?? widgets.indexOf(a)).compareTo(
        order[b['widget_id']] ?? widgets.indexOf(b),
      ),
    );
  var x = 0, y = 0, height = 0;
  return [
    for (final widget in sorted)
      (() {
        final type = catalog['types'][widget['type']];
        final w = min(columns, type['default_w'] as int),
            h = type['default_h'] as int;
        if (x + w > columns) {
          y += height;
          x = 0;
          height = 0;
        }
        final cell = <String, dynamic>{
          'widget_id': widget['widget_id'],
          'x': x,
          'y': y,
          'w': w,
          'h': h,
        };
        x += w;
        height = max(height, h);
        return cell;
      })(),
  ];
}

/// Anchor the moved widget, then push colliding widgets downward in stable order.
List<Json>? place(List<Json> cells, Json anchor, int columns, int maxRows) {
  if (anchor['x'] < 0 ||
      anchor['y'] < 0 ||
      anchor['w'] < 1 ||
      anchor['h'] < 1 ||
      anchor['x'] + anchor['w'] > columns ||
      anchor['y'] + anchor['h'] > maxRows) {
    return null;
  }
  final others =
      cells
          .where((c) => c['widget_id'] != anchor['widget_id'])
          .map(copyJson)
          .toList()
        ..sort((a, b) {
          final y = (a['y'] as int).compareTo(b['y'] as int);
          if (y != 0) return y;
          final x = (a['x'] as int).compareTo(b['x'] as int);
          return x != 0
              ? x
              : (a['widget_id'] as String).compareTo(b['widget_id'] as String);
        });
  final result = [copyJson(anchor)];
  for (final cell in others) {
    while (result.any((other) => overlaps(cell, other))) {
      cell['y'] = result
          .where((other) => overlaps(cell, other))
          .map((c) => c['y'] + c['h'] as int)
          .reduce(max);
    }
    if (cell['y'] + cell['h'] > maxRows) return null;
    result.add(cell);
  }
  return result;
}

Json newWidget(String type, Json catalog, PreferencesStore preferences) {
  final settings = copyJson(catalog['types'][type]['settings'] as Json);
  final data = preferences.saved['data_preferences'] as Json;
  if (type == 'metric_card') {
    settings['precision'] =
        data['precision_by_metric'][settings['metric']] ?? 1;
  }
  if (type == 'time_chart') {
    settings['window_minutes'] = data['recent_window_minutes'];
  }
  if (type == 'values_table') {
    settings['metrics'] = [...data['default_metrics'] as List];
  }
  if (type == 'log_table' && data['log_display'] != null) {
    settings.addAll(copyJson(data['log_display'] as Json));
  }
  return {'widget_id': widgetId(), 'type': type, 'settings': settings};
}
