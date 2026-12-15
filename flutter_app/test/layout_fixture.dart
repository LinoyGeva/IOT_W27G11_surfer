// Synthetic API fixtures, sourced from the shared catalog. No backend connection.
import 'dart:convert';
import 'dart:io';

import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/layout_model.dart';
import 'package:aerovision_dashboard/preferences.dart';

final layoutCatalog =
    jsonDecode(File('../contracts/layouts.json').readAsStringSync()) as Json;
Json layoutFixture(String context, {Json? data}) {
  final catalog = copyJson(layoutCatalog),
      logs = context.startsWith('admin_logs_');
  (catalog['types'] as Json).removeWhere(
    (_, definition) => definition['kind'] != (logs ? 'logs' : 'telemetry'),
  );
  final templates = (catalog['templates'][logs ? 'logs' : 'telemetry'] as List)
      .cast<Json>();
  final document = <String, dynamic>{
    'schema_version': 1,
    'widgets': [
      for (final template in templates)
        {
          'widget_id': template['widget_id'],
          'type': template['type'],
          'settings': {
            ...copyJson(catalog['types'][template['type']]['settings'] as Json),
            ...copyJson(template['settings'] as Json),
            if (template['type'] == 'time_chart' && data != null)
              'window_minutes': data['recent_window_minutes'],
          },
        },
    ],
    'arrangements': <String, dynamic>{},
  };
  for (final size in ['wide', 'medium', 'narrow']) {
    document['arrangements'][size] = arrangement(document, catalog, size);
  }
  catalog.remove('templates');
  return {
    'screen_context': context,
    'document': document,
    'revision': 0,
    'updated_at': null,
    'defaults': copyJson(document),
    'catalog': catalog,
  };
}
