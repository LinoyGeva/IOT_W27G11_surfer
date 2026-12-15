// Synthetic log data only. Backend tests independently enforce authorization.
import 'dart:async';
import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/logs_store.dart';
import 'package:aerovision_dashboard/logs_view.dart';
import 'package:aerovision_dashboard/preferences.dart';
import 'package:aerovision_dashboard/playback_time.dart';

import 'telemetry_fixture.dart' as fixture;
import 'layout_fixture.dart';

final catalog =
    jsonDecode(File('../contracts/logs.json').readAsStringSync()) as Json;
final prefsCatalog = jsonDecode(
  File('../contracts/preferences.json').readAsStringSync(),
) as Json;
final time = DateTime.utc(2026, 12, 12, 8);
String id(int n) => '00000000-0000-4000-8000-${n.toString().padLeft(12, '0')}';
Json record(int n, {DateTime? upload, String? occurred}) => {
  'log_id': id(n),
  'session_id': n.isEven ? null : id(999),
  'occurred_at':
      occurred ?? time.add(Duration(milliseconds: n)).toIso8601String(),
  'uploaded_at': (upload ?? time.add(Duration(milliseconds: n)))
      .toIso8601String(),
  'producer_id': 'synthetic-pi',
  'component': 'HUB',
  'level': n.isEven ? 'ERROR' : 'INFO',
  'event_code': 'SYNTHETIC_EVENT',
  'message': 'Synthetic log $n <script>alert(1)</script>',
  'context': {'input_mode': 'synthetic', 'n': n},
  'stack_trace': n.isEven ? 'Synthetic stack trace' : null,
};

class LogApi extends DashboardApi {
  LogApi() : super(fixture.FakeAuth());
  final records = <Json>[];
  final feeds = <fixture.FakeFeed>[], requests = <String>[];
  final checkpoints = <String, String>{};
  final pages =
      <String, ({List<Json> rows, int offset, String cursor, String at})>{};
  int pageSize = 30, sequence = 0;
  bool denied = false, offline = false;
  Completer<Json>? delayed;
  @override
  EventFeed subscribe(String path) {
    requests.add(path);
    final feed = fixture.FakeFeed();
    feeds.add(feed);
    return feed;
  }

  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    requests.add(path);
    final uri = Uri.parse(path);
    if (uri.path.startsWith('/layouts/')) {
      return layoutFixture(uri.pathSegments.last);
    }
    if (denied) throw const ApiException('Admin access revoked.', status: 403);
    if (offline) throw const ApiException('Synthetic offline.');
    if (uri.path == '/logs/options') {
      return {...catalog, 'columns': prefsCatalog['log_columns']};
    }
    if (delayed != null) {
      final pending = delayed!;
      delayed = null;
      return pending.future;
    }
    final q = uri.queryParameters;
    List<Json> rows;
    int offset;
    String cursor, at;
    if (q['cursor'] != null) {
      final page = pages[q['cursor']]!;
      rows = page.rows;
      offset = page.offset;
      cursor = page.cursor;
      at = page.at;
    } else {
      rows = records.map(copyJson).toList()
        ..sort((a, b) {
          final cmp = DateTime.parse(a['uploaded_at'] as String)
              .compareTo(DateTime.parse(b['uploaded_at'] as String));
          return cmp != 0
              ? cmp
              : (a['log_id'] as String).compareTo(b['log_id'] as String);
        });
      at = rows.isEmpty
          ? DateTime.utc(1970).toIso8601String()
          : rows.last['uploaded_at'] as String;
      cursor = 'opaque-sync-${sequence++}';
      checkpoints[cursor] = at;
      offset = 0;
      if (q['mode'] == 'catchup') {
        final from = DateTime.parse(checkpoints[q['since']]!);
        rows = rows
            .where(
              (row) =>
                  !DateTime.parse(row['uploaded_at'] as String).isBefore(from),
            )
            .toList();
      }
      final levels =
          q['levels']?.split(',') ??
          ['DEBUG', 'INFO', 'WARN', 'ERROR', 'UNKNOWN'];
      rows = rows
          .where(
            (row) =>
                levels.contains(row['level']) &&
                (q['message'] == null ||
                    (row['message'] as String).toLowerCase().contains(
                      q['message']!.toLowerCase(),
                    )) &&
                (q['session_scope'] != 'none' || row['session_id'] == null),
          )
          .toList();
      if (q['mode'] != 'catchup') rows = rows.reversed.toList();
    }
    final limit = int.parse(q['limit'] ?? '100'),
        end = (offset + (limit < pageSize ? limit : pageSize)).clamp(
          0,
          rows.length,
        );
    String? next;
    if (end < rows.length) {
      next = 'opaque-page-${sequence++}';
      pages[next] = (rows: rows, offset: end, cursor: cursor, at: at);
    }
    return {
      'items': rows.sublist(offset, end),
      'scanned': end - offset,
      'next_cursor': next,
      'sync_cursor': cursor,
      'sync_at': at,
    };
  }
}

LogsStore state(LogApi api, {bool live = true}) {
  final store = LogsStore(
    api,
    live: live,
    defaults: prefsCatalog['log_defaults'] as Json,
    now: () => time.add(const Duration(hours: 1)),
  )..active = true;
  addTearDown(api.dispose);
  addTearDown(store.dispose);
  return store;
}

PreferencesStore preferences(LogApi api) => PreferencesStore(api)
  ..accept({
    'settings': {
      'timezone': 'UTC',
      'speed_unit': 'kmh',
      'theme': 'light',
      'data_preferences': {'log_display': prefsCatalog['log_defaults']},
    },
    'options': {
      'log_columns': prefsCatalog['log_columns'],
      'log_levels': catalog['levels'],
    },
  });
void main() {
  test('live initializes with exactly the latest 100 and replays boundary IDs without duplicating rows', () async {
    final api = LogApi()
      ..records.addAll(List.generate(150, (n) => record(n + 1)));
    final store = state(api);
    await store.refresh();
    expect(store.rows.length, 100);
    expect(store.rows.first['log_id'], id(150));
    expect(store.current, true);
    await store.refresh();
    expect(store.rows.length, 100);
    expect(store.rows.map((r) => r['log_id']).toSet().length, 100);
  });
  test('late occurrence errors catch up by upload time with full multi-page recovery', () async {
    final api = LogApi()..records.add(record(1));
    final store = state(api);
    await store.refresh();
    api.records.addAll(
      List.generate(90, (n) => record(n + 2, occurred: '2020-01-01T00:00:00Z')),
    );
    await store.refresh();
    expect(store.rows.length, 91);
    expect(store.rows.first['occurred_at'], '2020-01-01T00:00:00Z');
    expect(store.current, true);
    expect(
      api.requests
          .where(
            (path) => path.contains('mode=catchup') && path.contains('cursor='),
          )
          .isNotEmpty,
      true,
    );
  });
  test('pause freezes exact rows/details and counts new matches; resume reloads all paused pages', () async {
    final api = LogApi()..records.add(record(1));
    final store = state(api);
    await store.refresh();
    store.select(store.rows.first);
    store.pause();
    api.records.addAll(List.generate(70, (n) => record(n + 2)));
    await store.refresh();
    expect(store.rows.length, 1);
    expect(store.pendingCount, 70);
    expect(store.selected!['log_id'], id(1));
    await store.refresh();
    expect(store.pendingCount, 70);
    await store.resume();
    expect(store.rows.length, 71);
    expect(store.pendingCount, 0);
    expect(store.paused, false);
    expect(store.selected!['log_id'], id(1));
  });
  test('same-upload-time lower-ID arrivals are counted once, including while paused', () async {
    final api = LogApi()..records.add(record(20, upload: time));
    final store = state(api);
    await store.refresh();
    store.pause();
    api.records.add(record(1, upload: time));
    await store.refresh();
    await store.refresh();
    expect(store.pendingCount, 1);
    await store.resume();
    expect(store.rows.map((r) => r['log_id']).toSet(), {id(1), id(20)});
  });
  test(
    'initial same-time boundary warmup does not report older records as new',
    () async {
      final api = LogApi()
        ..records.addAll(
          List.generate(180, (n) => record(n + 1, upload: time)),
        );
      final store = state(api);
      await store.refresh();
      expect(store.rows.length, 100);
      store.pause();
      await store.refresh();
      expect(store.pendingCount, 0);
      expect(store.rows.length, 100);
    },
  );
  test(
    'live buffers stay at 1000 rows and selected details survive eviction',
    () async {
      final api = LogApi()
        ..pageSize = 100
        ..records.add(record(1));
      final store = state(api);
      await store.refresh();
      store.select(store.rows.first);
      api.records.addAll(List.generate(1200, (n) => record(n + 2)));
      await store.refresh();
      expect(store.rows.length, 1000);
      expect(store.rows.first['log_id'], id(1201));
      expect(store.selected!['log_id'], id(1));
    },
  );
  test(
    'new filter requests supersede old responses and clear selected details',
    () async {
      final api = LogApi()..records.addAll([record(1), record(2)]);
      final store = state(api);
      await store.refresh();
      store.select(store.rows.first);
      final delayed = Completer<Json>();
      api.delayed = delayed;
      final old = store.refresh();
      await store.apply({
        'levels': ['ERROR'],
        'session_scope': 'all',
      });
      delayed.complete({
        'items': [record(999)],
        'next_cursor': null,
        'sync_cursor': 'old',
        'sync_at': time.toIso8601String(),
      });
      await old;
      expect(store.rows.map((r) => r['log_id']).toList(), [id(2)]);
      expect(store.selected, null);
    },
  );
  test('revocation clears paused rows, pending counters and details and advances the table cache version', () async {
    final api = LogApi()..records.add(record(1));
    final store = state(api);
    await store.refresh();
    store.select(store.rows.first);
    store.pause();
    final version = store.viewVersion;
    api.denied = true;
    await store.refresh();
    expect(store.rows, isEmpty);
    expect(store.selected, null);
    expect(store.pendingCount, 0);
    expect(store.viewVersion, greaterThan(version));
  });
  test('historical searches page without appending or retaining an unbounded record list', () async {
    final api = LogApi()
      ..records.addAll(List.generate(160, (n) => record(n + 1)));
    final store = state(api, live: false);
    await store.refresh();
    expect(store.rows.length, 100);
    expect(store.nextCursor, isNotNull);
    await store.nextPage();
    expect(store.rows.length, 60);
    expect(store.nextCursor, null);
  });
  testWidgets(
    'reconnect/polling recover missed logs and hiding stops subscriptions and clears private data',
    (tester) async {
      final api = LogApi()..records.add(record(1));
      final store = LogsStore(
        api,
        live: true,
        defaults: prefsCatalog['log_defaults'] as Json,
      );
      addTearDown(api.dispose);
      addTearDown(store.dispose);
      store.start();
      await tester.pump();
      await tester.pump();
      api.records.add(record(2));
      api.feeds.single.connection.value = 'Reconnecting';
      api.feeds.single.controller.add('sync_required');
      await tester.pump();
      await tester.pump();
      expect(store.rows.length, 2);
      api.records.add(record(3));
      await tester.pump(const Duration(seconds: 5));
      await tester.pump();
      expect(store.rows.length, 3);
      store.stop();
      expect(api.feeds.single.closed, true);
      expect(store.rows, isEmpty);
    },
  );
  testWidgets(
    'historical permission pulses clear cached records after role loss',
    (tester) async {
      final api = LogApi()..records.add(record(1));
      final store = LogsStore(
        api,
        live: false,
        defaults: prefsCatalog['log_defaults'] as Json,
        now: () => time.add(const Duration(hours: 1)),
      );
      addTearDown(api.dispose);
      addTearDown(store.dispose);
      store.start();
      await tester.pump();
      await tester.pump();
      expect(store.rows, isNotEmpty);
      api.denied = true;
      await tester.pump(const Duration(seconds: 5));
      await tester.pump();
      expect(store.rows, isEmpty);
      expect(store.current, false);
    },
  );
  for (final width in [390.0, 1400.0]) {
    testWidgets(
      'live log screen, literal details and saved layouts render at width $width',
      (tester) async {
        tester.view.physicalSize = Size(width, 1200);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        final api = LogApi()..records.add(record(2)),
            prefs = preferences(LogApi());
        addTearDown(api.dispose);
        addTearDown(prefs.api.dispose);
        addTearDown(prefs.dispose);
        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: LogsPage(api: api, preferences: prefs, live: true),
            ),
          ),
        );
        await tester.pump();
        await tester.pump();
        await tester.pump();
        expect(find.text('Live Logs'), findsOneWidget);
        final scroll = tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position;
        scroll.jumpTo(scroll.maxScrollExtent);
        await tester.pump();
        expect(find.text('Edit screen'), findsOneWidget);
        final table = find.byType(LogTable);
        expect(table, findsOneWidget);
        tester.widget<LogTable>(table).select(record(2));
        await tester.pump();
        expect(
          find
              .byType(SelectableText)
              .evaluate()
              .any(
                (element) =>
                    (element.widget as SelectableText).data?.contains(
                      '<script>alert(1)</script>',
                    ) ??
                    false,
              ),
          true,
        );
        expect(tester.takeException(), null);
        await tester.pumpWidget(const SizedBox());
      },
    );
  }
  testWidgets(
    'scrolling log tables hold visible rows until Show latest and revocation clears held caches',
    (tester) async {
      final api = LogApi(), prefs = preferences(LogApi());
      addTearDown(api.dispose);
      addTearDown(prefs.dispose);
      addTearDown(prefs.api.dispose);
      var rows = List.generate(50, (n) => record(n + 1));
      var version = 'original';
      late StateSetter change;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: StatefulBuilder(
              builder: (_, setState) {
                change = setState;
                return LogTable(
                  title: 'Logs',
                  rows: rows,
                  selected: null,
                  configuration: {
                    ...prefsCatalog['log_defaults'],
                    'visible_columns': ['message'],
                  },
                  columns: prefsCatalog['log_columns'] as Json,
                  timezone: 'UTC',
                  queryKey: version,
                  select: (_) {},
                );
              },
            ),
          ),
        ),
      );
      final scrolling = find.byType(ListView).first;
      await tester.drag(scrolling, const Offset(0, -200));
      await tester.pump();
      final before = tester
          .state<ScrollableState>(find.byType(Scrollable).last)
          .position
          .pixels;
      change(() => rows = [record(51), ...rows]);
      await tester.pump();
      expect(find.text('Show latest'), findsOneWidget);
      expect(
        tester
            .state<ScrollableState>(find.byType(Scrollable).last)
            .position
            .pixels,
        before,
      );
      change(() {
        rows = [];
        version = 'revoked';
      });
      await tester.pump();
      expect(find.textContaining('Synthetic log'), findsNothing);
      expect(find.text('No logs match this table’s filters.'), findsOneWidget);
    },
  );
  test('explicit historical ISO times accept fractional seconds without normalizing invalid dates', () {
    expect(
      parsePlaybackTime('2026-12-12T08:00:00.123456789Z', 'UTC'),
      time.add(const Duration(microseconds: 123456)),
    );
    expect(
      parsePlaybackTime('2026-12-12T10:00:00.125+02:00', 'Asia/Jerusalem'),
      time.add(const Duration(milliseconds: 125)),
    );
    expect(
      () => parsePlaybackTime('2026-02-30T08:00:00.123Z', 'UTC'),
      throwsFormatException,
    );
  });
  testWidgets(
    'Historical Logs can apply the initial fractional ISO range and restore saved filters',
    (tester) async {
      final api = LogApi()..records.add(record(2)),
          prefs = preferences(LogApi());
      addTearDown(api.dispose);
      addTearDown(prefs.api.dispose);
      addTearDown(prefs.dispose);
      tester.view.physicalSize = const Size(1400, 1200);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: LogsPage(api: api, preferences: prefs, live: false),
          ),
        ),
      );
      await tester.pump();
      await tester.pump();
      await tester.pump();
      await tester.ensureVisible(find.text('Apply filters'));
      await tester.tap(find.text('Apply filters'));
      await tester.pump();
      await tester.pump();
      final applied = api.requests
          .where((path) => path.contains('mode=history'))
          .length;
      expect(applied, greaterThanOrEqualTo(2));
      await tester.ensureVisible(find.text('Clear filters'));
      await tester.tap(find.text('Clear filters'));
      await tester.pump();
      await tester.pump();
      expect(
        api.requests.where((path) => path.contains('mode=history')).length,
        greaterThan(applied),
      );
      expect(
        find.textContaining('Use YYYY-MM-DD HH:mm:ss, optionally'),
        findsNothing,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
}
