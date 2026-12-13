// Synthetic live state only. Emulator tests independently enforce authorization.
import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/preferences.dart';

import 'layout_fixture.dart';

class FakeAuth extends Fake implements FirebaseAuth {}

final metrics =
    jsonDecode(File('../contracts/metrics.json').readAsStringSync())['metrics']
        as Json;
final policy = {
  for (final stream in ['atlas', 'heart_rate', 'motion'])
    stream: {'fresh_ms': 5000, 'stale_ms': 15000, 'future_tolerance_ms': 5000},
};
final at = DateTime.utc(2026, 12, 12, 8);
Json metadata(String id, {bool longName = false}) => {
  'session': {
    'session_id': id,
    'user_id': 'owner-$id',
    'display_name': 'Synthetic $id',
    'started_at': at.subtract(const Duration(minutes: 10)).toIso8601String(),
    'ended_at': null,
  },
  'owner': {
    'user_id': 'owner-$id',
    'display_name': longName
        ? 'Synthetic ${id.padRight(65, 'x')}'
        : 'Synthetic $id',
  },
  'matching_groups': [],
};
Json latest(double speed, DateTime time) => {
  'as_of': time.toIso8601String(),
  'streams': {
    for (final stream in policy.keys)
      stream: {
        'sample_id': 'synthetic-sample',
        'observed_at': time
            .subtract(const Duration(seconds: 1))
            .toIso8601String(),
        'freshness': 'fresh',
      },
  },
  'metrics': {
    for (final entry in metrics.entries)
      entry.key: {
        'value': entry.key == 'speed'
            ? speed
            : entry.key == 'heel'
            ? 190.0
            : 0.0,
        'availability': 'available',
        'unit': entry.value['storage_unit'],
        'observed_at': time
            .subtract(const Duration(seconds: 1))
            .toIso8601String(),
        'sample_id': 'synthetic-sample',
      },
  },
};
Json chart(String metric, DateTime time) {
  final point = {
    'at': time.subtract(const Duration(seconds: 1)).toIso8601String(),
    'value': 0.0,
    'sample_id': 'synthetic-sample',
  };
  return {
    'metric': metric,
    'unit': metrics[metric]['storage_unit'],
    'from': time.subtract(const Duration(minutes: 5)).toIso8601String(),
    'to': time.toIso8601String(),
    'aggregation': 'min_max_first_last',
    'max_gap_ms': 15000,
    'scanned_samples': 1,
    'buckets': [
      {
        'from': point['at'],
        'to': point['at'],
        'first': point,
        'last': point,
        'min': point,
        'max': point,
        'count': 1,
        'has_gap': false,
      },
    ],
  };
}

class FakeFeed implements EventFeed {
  final controller = StreamController<String>.broadcast();
  @override
  final connection = ValueNotifier<String>('Connected');
  @override
  Stream<String> get events => controller.stream;
  bool closed = false;
  @override
  void close() {
    if (closed) return;
    closed = true;
    unawaited(controller.close());
    connection.dispose();
  }
}

class LiveApi extends DashboardApi {
  LiveApi() : super(FakeAuth());
  double speed = 0;
  DateTime time = at;
  final denied = <String>{}, ended = <String>{}, brokenCharts = <String>{};
  bool offline = false, disabled = false, conflict = false, longNames = false;
  final requests = <String>[], writes = <Json>[], feeds = <FakeFeed>[];
  Completer<Json>? delayed;
  Json? layoutOverride;
  @override
  EventFeed subscribe(String path) {
    requests.add(path);
    final feed = FakeFeed();
    feeds.add(feed);
    return feed;
  }

  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    requests.add(path);
    final uri = Uri.parse(path);
    if (offline) throw const ApiException('Synthetic offline.');
    if (disabled) {
      throw const ApiException('Synthetic access changed.', status: 401);
    }
    if (uri.path.startsWith('/layouts/')) {
      final response = layoutFixture(uri.pathSegments.last);
      if (layoutOverride != null) {
        response['document'] = copyJson(layoutOverride!);
      }
      return response;
    }
    if (uri.path == '/settings') {
      writes.add(body!);
      if (conflict) throw const ApiException('Settings conflict.', status: 409);
      return {
        'settings': {
          'revision': 1,
          'data_preferences': body['data_preferences'],
          'timezone': 'UTC',
          'theme': 'light',
          'speed_unit': 'kmh',
        },
        'options': {'metrics': metrics},
      };
    }
    if (uri.path == '/live/snapshot') {
      if (delayed != null) {
        final pending = delayed!;
        delayed = null;
        return pending.future;
      }
      final ids = uri.queryParameters['session_ids']!.split(',');
      if (ids.any(denied.contains)) {
        throw const ApiException('Unavailable.', status: 404);
      }
      return {
        'as_of': time.toIso8601String(),
        'stream_policy': policy,
        'items': [
          for (final id in ids)
            {
              'metadata': metadata(id, longName: longNames)
                ..['session']['ended_at'] = ended.contains(id)
                    ? time.toIso8601String()
                    : null,
              'latest': ended.contains(id) ? null : latest(speed, time),
            },
        ],
      };
    }
    final id = uri.pathSegments[1];
    if (denied.contains(id)) {
      throw const ApiException('Unavailable.', status: 404);
    }
    if (uri.path.endsWith('/series')) {
      if (brokenCharts.contains(id)) {
        throw const ApiException('Synthetic chart unavailable.', status: 500);
      }
      return chart(uri.queryParameters['metric']!, time);
    }
    return metadata(id, longName: longNames);
  }
}

PreferencesStore preferences(LiveApi api) => PreferencesStore(api)
  ..accept({
    'settings': {
      'revision': 0,
      'timezone': 'UTC',
      'theme': 'light',
      'speed_unit': 'kmh',
      'data_preferences': {
        'recent_window_minutes': 5,
        'default_metrics': ['speed', 'heart_rate', 'heel', 'trim'],
        'precision_by_metric': {
          'speed': 1,
          'heart_rate': 0,
          'heel': 1,
          'trim': 1,
        },
        'schema_version': 1,
      },
    },
    'options': {'metrics': metrics},
  });
Future<void> click(WidgetTester tester, Finder finder) async {
  await tester.ensureVisible(finder);
  await tester.pump();
  await tester.tap(finder);
  await tester.pump();
}
