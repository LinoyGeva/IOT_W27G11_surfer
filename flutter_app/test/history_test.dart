// Synthetic batched recordings. Authorization is independently tested in Firebase.
import 'dart:async';
import 'dart:math' as math;

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/history_data.dart';
import 'package:aerovision_dashboard/history_store.dart';
import 'package:aerovision_dashboard/history_view.dart';
import 'package:aerovision_dashboard/playback_time.dart';
import 'package:aerovision_dashboard/telemetry_chart.dart';
import 'package:aerovision_dashboard/telemetry_status.dart';

import 'telemetry_fixture.dart' as fixture;
import 'layout_fixture.dart';

import 'package:aerovision_dashboard/widget_configuration.dart';

Json sample(int offset, int id, [num? speed]) => {
  'sample_id': id.toString().padLeft(4, '0'),
  'session_id': 'one',
  'received_at': fixture.at
      .add(Duration(milliseconds: offset))
      .toIso8601String(),
  'sog_mps': speed,
  'heel_raw_deg': 190,
  'bpm': speed,
  'acc': {'x': speed, 'y': 0, 'z': 9.81},
  'source_timestamp_ns': '9007199254740993',
  'source_clock': 'synthetic',
};

class HistoryApi extends fixture.LiveApi {
  final ranges = <String, (int, int)>{
    'one': (0, 120000),
    'two': (30000, 90000),
  };
  final versions = <String, int>{};
  final raw = <String, Map<String, List<Json>>>{};
  int pageSize = 2;
  bool empty = false, repeating = false;
  Completer<Json>? pendingManifest, pendingPage;
  HistoryApi() {
    for (final id in ranges.keys) {
      raw[id] = {
        'atlas': [
          sample(0, 1, 0),
          sample(2000, 2, 8),
          sample(2000, 3, 0),
          sample(3000, 4, null),
          sample(8000, 5, 4),
          sample(50000, 6, 6),
          sample(120000, 7, 7),
        ],
        'heart_rate': [sample(18000, 8, 100)],
        'motion': [sample(19000, 9, 0)],
      };
    }
  }
  Json manifest(List<String> ids) => {
    'common_start': fixture.at
        .add(
          Duration(
            milliseconds: ids.map((id) => ranges[id]!.$1).reduce(math.max),
          ),
        )
        .toIso8601String(),
    'common_end': fixture.at
        .add(
          Duration(
            milliseconds: ids.map((id) => ranges[id]!.$2).reduce(math.min),
          ),
        )
        .toIso8601String(),
    'metrics': fixture.metrics,
    'stream_policy': fixture.policy,
    'items': [
      for (final id in ids)
        {
          'metadata': fixture.metadata(id)
            ..['session'] = {
              ...fixture.metadata(id)['session'] as Json,
              'started_at': fixture.at
                  .add(Duration(milliseconds: ranges[id]!.$1))
                  .toIso8601String(),
              'ended_at': fixture.at
                  .add(Duration(milliseconds: ranges[id]!.$2))
                  .toIso8601String(),
            },
          'data_version': '${versions[id] ?? 0}',
        },
    ],
  };
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    final uri = Uri.parse(path);
    if (uri.path != '/history/manifest' && !uri.path.endsWith('/samples')) {
      return super.request(method, path, body);
    }
    requests.add(path);
    if (disabled) throw const ApiException('Access changed.', status: 401);
    if (offline) throw const ApiException('Offline.');
    final ids =
        uri.queryParameters['session_ids']?.split(',') ?? [uri.pathSegments[1]];
    if (ids.any(denied.contains)) {
      throw const ApiException('Unavailable.', status: 404);
    }
    if (empty) throw const ApiException('No common time range.', status: 422);
    if (uri.path == '/history/manifest') {
      if (pendingManifest != null) {
        final pending = pendingManifest!;
        pendingManifest = null;
        return pending.future;
      }
      return manifest(ids);
    }
    if (pendingPage != null) {
      final pending = pendingPage!;
      pendingPage = null;
      return pending.future;
    }
    final from = DateTime.parse(uri.queryParameters['from']!),
        to = DateTime.parse(uri.queryParameters['to']!);
    final rows = raw[ids.single]![uri.queryParameters['stream']]!.where((row) {
      final at = DateTime.parse(row['received_at'] as String);
      return !at.isBefore(from) && !at.isAfter(to);
    }).toList();
    final offset = int.parse(uri.queryParameters['cursor'] ?? '0'),
        end = math.min(rows.length, offset + pageSize);
    return {
      'items': rows.sublist(offset, end),
      'next_cursor': repeating
          ? '0'
          : end < rows.length
          ? '$end'
          : null,
    };
  }

  int get pageRequests =>
      requests.where((path) => path.contains('/samples?')).length;
}

HistoryStore state(
  HistoryApi api, {
  List<String> ids = const ['one'],
  Duration Function()? elapsed,
}) {
  final store = HistoryStore(api, ids, elapsed: elapsed)..active = true;
  addTearDown(api.dispose);
  addTearDown(store.dispose);
  return store;
}

int position(HistoryStore store) =>
    store.cursor!.difference(fixture.at).inMilliseconds;
void main() {
  test('loads all streams in pages once; seeking, stepping and playback do not issue requests', () async {
    var elapsed = Duration.zero;
    final api = HistoryApi();
    final store = state(api, elapsed: () => elapsed);
    await store.refresh();
    final source = store.api as HistoryApi,
        count = (store.api as HistoryApi).requests.length;
    expect(source.pageRequests, 6);
    expect(store.sampleCount, 9);
    await store.seek(fixture.at.add(const Duration(seconds: 30)));
    await store.step('next');
    store.play();
    elapsed = const Duration(seconds: 10);
    await store.tick();
    store.pause();
    expect(source.requests.length, count);
    expect(elapsed.inSeconds, 10);
  });
  test('local values preserve zero, equal-time ID ties, newest nulls, independent ages and no future fill', () async {
    final store = state(HistoryApi());
    await store.refresh();
    Json values() => store.snapshot!['items'][0]['latest'] as Json;
    expect(values()['metrics']['speed']['value'], 0);
    expect(values()['metrics']['heart_rate']['sample_id'], null);
    await store.seek(fixture.at.add(const Duration(seconds: 2)));
    expect(values()['metrics']['speed']['value'], 0);
    expect(values()['metrics']['speed']['sample_id'], '0003');
    await store.seek(fixture.at.add(const Duration(seconds: 3)));
    expect(values()['metrics']['speed']['availability'], 'missing');
    await store.seek(fixture.at.add(const Duration(seconds: 24)));
    expect(values()['metrics']['speed']['availability'], 'stale');
    expect(values()['metrics']['heart_rate']['value'], 100);
    expect(values()['metrics']['acc_x']['value'], 0);
    expect(
      values()['streams']['motion']['source_timestamp_ns'],
      '9007199254740993',
    );
    await store.seek(fixture.at.add(const Duration(seconds: 120)));
    expect(values()['metrics']['speed']['value'], 7);
  });
  test(
    'all variable graphs cover the entire range and keep envelope gaps',
    () async {
      final store = state(HistoryApi());
      await store.refresh();
      for (final metric in fixture.metrics.keys) {
        final graph = store.seriesFor('one', metric)!;
        expect(graph['from'], fixture.at.toIso8601String());
        expect(
          graph['to'],
          fixture.at.add(const Duration(minutes: 2)).toIso8601String(),
        );
        expect((graph['buckets'] as List).length, lessThanOrEqualTo(300));
      }
      final graph = store.seriesFor('one', 'speed')!;
      expect((graph['buckets'] as List).any((b) => b['has_gap'] == true), true);
      final before = (store.api as HistoryApi).requests.length;
      await store.setCharts([
        {
          'metric': 'heart_rate',
          'minutes': 1,
          'ids': ['one'],
        },
      ]);
      expect(store.charts.values.single['to'], graph['to']);
      expect((store.api as HistoryApi).requests.length, before);
    },
  );
  test(
    'monotonic playback supports all rates, pause and exact endpoint clamping',
    () async {
      var elapsed = Duration.zero;
      final store = state(HistoryApi(), elapsed: () => elapsed);
      await store.refresh();
      var expected = 0;
      for (final rate in [0.25, 0.5, 1.0, 2.0, 4.0]) {
        store.setRate(rate);
        store.play();
        elapsed += const Duration(seconds: 1);
        await store.tick();
        expected += (1000 * rate).round();
        expect(position(store), expected);
      }
      store.pause();
      elapsed += const Duration(seconds: 50);
      await store.tick();
      expect(position(store), expected);
      store.play();
      elapsed += const Duration(minutes: 5);
      await store.tick();
      expect(position(store), 120000);
      expect(store.playing, false);
      await store.jump(-10);
      expect(position(store), 110000);
      await store.jump(100);
      expect(position(store), 120000);
    },
  );
  test(
    'segments loop only explicit positive bounds and reset to the full range',
    () async {
      var elapsed = Duration.zero;
      final store = state(HistoryApi(), elapsed: () => elapsed);
      await store.refresh();
      store.setSegment(
        fixture.at.add(const Duration(seconds: 10)),
        fixture.at.add(const Duration(seconds: 20)),
      );
      store.loop = true;
      store.play();
      elapsed = const Duration(seconds: 35);
      await store.tick();
      expect(position(store), 15000);
      expect(store.playing, true);
      store.loop = false;
      elapsed = const Duration(seconds: 40);
      await store.tick();
      expect(position(store), 20000);
      expect(store.playing, false);
      store.resetRange();
      expect(store.start, fixture.at);
      expect(store.loop, false);
      expect(
        () => store.setSegment(fixture.at, fixture.at),
        throwsFormatException,
      );
    },
  );
  test('sample steps stay in a focused stream, group timestamp ties and fall back HR then motion', () async {
    final api = HistoryApi();
    final store = state(api);
    store.focus = 'one';
    await store.refresh();
    await store.step('next');
    expect(position(store), 2000);
    await store.step('next');
    expect(position(store), 3000);
    await store.step('previous');
    expect(position(store), 2000);
    final recording = RecordedSession('test', {
      'heart_rate': [sample(18000, 8, 100)],
      'motion': [sample(19000, 9, 0)],
    });
    expect(
      recording.step(
        fixture.at,
        fixture.at,
        fixture.at.add(const Duration(minutes: 2)),
        true,
      ),
      fixture.at.add(const Duration(seconds: 18)),
    );
  });
  test('unchanged invalidations fetch only a manifest; changed versions reload buffered samples without rewinding', () async {
    final api = HistoryApi();
    final store = state(api);
    await store.refresh();
    await store.seek(fixture.at.add(const Duration(seconds: 60)));
    final pages = api.pageRequests;
    await store.refresh();
    expect(api.pageRequests, pages);
    api.raw['one']!['atlas']!.add(sample(59000, 10, 9));
    api.versions['one'] = 1;
    await store.refresh();
    expect(position(store), 60000);
    expect(
      store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
      9,
    );
    expect(store.sampleCount, 10);
    expect(api.pageRequests, greaterThan(pages));
    await store.refresh(force: true);
    expect(store.sampleCount, 10);
  });
  test('batch refresh publishes atomically and a seek during loading keeps the newest local cursor', () async {
    final api = HistoryApi();
    final store = state(api);
    await store.refresh();
    final pending = Completer<Json>();
    api.pendingManifest = pending;
    final refreshing = store.refresh();
    await store.seek(fixture.at.add(const Duration(seconds: 60)));
    pending.complete(api.manifest(['one']));
    await refreshing;
    expect(position(store), 60000);
    expect(store.loading, false);
  });
  test('stopped views discard raw caches and ignore a delayed batch', () async {
    final api = HistoryApi(), pending = Completer<Json>();
    final store = state(api);
    api.pendingPage = pending;
    final loading = store.refresh();
    await Future<void>.delayed(Duration.zero);
    store.stop();
    pending.complete({
      'items': [sample(0, 1, 0)],
      'next_cursor': null,
    });
    await loading;
    expect(store.snapshot, null);
    expect(store.sampleCount, 0);
    expect(store.metrics, isEmpty);
  });
  test('newer batch loads supersede older data responses', () async {
    final api = HistoryApi(), pending = Completer<Json>();
    final store = state(api);
    api.pendingPage = pending;
    final old = store.refresh();
    await Future<void>.delayed(Duration.zero);
    await store.refresh(force: true);
    await store.seek(fixture.at.add(const Duration(seconds: 50)));
    pending.complete({
      'items': [sample(0, 1, 999)],
      'next_cursor': null,
    });
    await old;
    expect(position(store), 50000);
    expect(
      store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
      6,
    );
  });
  test('permission loss clears all raw data and retains only authorized selections', () async {
    final api = HistoryApi();
    final store = state(api, ids: ['one', 'two']);
    await store.refresh();
    api.denied.add('two');
    await store.refresh();
    await Future<void>.delayed(Duration.zero);
    expect(store.ids, ['one']);
    expect(store.snapshot!['items'], hasLength(1));
    api.disabled = true;
    await store.refresh();
    expect(store.ids, isEmpty);
    expect(store.sampleCount, 0);
    expect(store.snapshot, null);
  });
  test('overlap changes clamp only when needed and removal reuses remaining loaded sessions', () async {
    final api = HistoryApi();
    final store = state(api);
    await store.refresh();
    await store.seek(fixture.at.add(const Duration(seconds: 50)));
    store.ids.add('two');
    await store.refresh();
    expect(position(store), 50000);
    final pages = api.pageRequests;
    await store.remove('two');
    expect(position(store), 50000);
    expect(api.pageRequests, pages);
    await store.remove('one');
    expect(store.ids, isEmpty);
    expect(store.sampleCount, 0);
  });
  test('whole recordings longer than 24 hours use inclusive chunks and deduplicate boundary IDs', () async {
    final api = HistoryApi()..ranges['one'] = (0, 25 * 3600000);
    api.raw['one']!['atlas'] = [
      sample(24 * 3600000, 20, 4),
      sample(25 * 3600000, 21, 5),
    ];
    final store = state(api);
    await store.refresh();
    expect(store.sampleCount, 4);
    expect(api.requests.where((p) => p.contains('/samples?')).length, 6);
    await store.seek(fixture.at.add(const Duration(hours: 25)));
    expect(
      store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
      5,
    );
  });
  test('nonadvancing pagination and empty overlap never display partial recordings', () async {
    final api = HistoryApi()..repeating = true;
    final store = state(api);
    await store.refresh();
    expect(store.error, contains('pagination'));
    expect(store.sampleCount, 0);
    expect(store.snapshot, null);
    api.repeating = false;
    api.empty = true;
    await store.refresh();
    expect(store.error, contains('common time range'));
    expect(store.snapshot, null);
  });
  test(
    'go-to-time validates dates, UTC offsets and exact timezone wall time',
    () {
      expect(
        parsePlaybackTime('2026-12-12 10:00:00', 'UTC'),
        DateTime.utc(2026, 12, 12, 10),
      );
      expect(
        parsePlaybackTime('2026-12-12T10:00:00+02:00', 'Asia/Jerusalem'),
        DateTime.utc(2026, 12, 12, 8),
      );
      expect(
        parsePlaybackTime(
          '2026-12-12 10:00:00',
          'synthetic',
          wallTime: (utc, _) => utc.add(const Duration(hours: 2)),
        ),
        DateTime.utc(2026, 12, 12, 8),
      );
      for (final value in [
        '2026-02-30 10:00:00',
        '10:00',
        '2026-12-12 24:00:00',
        '2026-12-12 10:00:00+25:00',
      ]) {
        expect(() => parsePlaybackTime(value, 'UTC'), throwsFormatException);
      }
    },
  );
  test('DST gap and ambiguous local time require explicit correction', () {
    final transition = DateTime.utc(2026, 3, 29, 1);
    DateTime gap(DateTime at, String _) =>
        at.add(Duration(hours: at.isBefore(transition) ? 1 : 2));
    expect(
      () =>
          parsePlaybackTime('2026-03-29 02:30:00', 'synthetic', wallTime: gap),
      throwsFormatException,
    );
    final back = DateTime.utc(2026, 10, 25, 1);
    DateTime fold(DateTime at, String _) =>
        at.add(Duration(hours: at.isBefore(back) ? 2 : 1));
    expect(
      () =>
          parsePlaybackTime('2026-10-25 02:30:00', 'synthetic', wallTime: fold),
      throwsFormatException,
    );
    expect(
      parsePlaybackTime(
        '2026-10-25 02:30:00+01:00',
        'synthetic',
        wallTime: fold,
      ),
      DateTime.utc(2026, 10, 25, 1, 30),
    );
  });
  testWidgets(
    'go-to-time dialog rejects invalid and out-of-range dates then returns a UTC instant',
    (tester) async {
      (DateTime, DateTime?)? result;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: Builder(
              builder: (context) => TextButton(
                onPressed: () async {
                  result = await showDialog<(DateTime, DateTime?)>(
                    context: context,
                    builder: (_) => PlaybackTimeDialog(
                      timezone: 'UTC',
                      from: fixture.at,
                      to: fixture.at.add(const Duration(minutes: 2)),
                    ),
                  );
                },
                child: const Text('Open time'),
              ),
            ),
          ),
        ),
      );
      await tester.tap(find.text('Open time'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField), '2026-02-30 08:00:00');
      await tester.tap(find.text('Go'));
      await tester.pump();
      expect(find.text('Enter a valid full date and time.'), findsOneWidget);
      await tester.enterText(find.byType(TextField), '2026-12-12 07:00:00Z');
      await tester.tap(find.text('Go'));
      await tester.pump();
      expect(
        find.text('Choose a time within the active range.'),
        findsOneWidget,
      );
      await tester.enterText(find.byType(TextField), '2026-12-12 08:01:00Z');
      await tester.tap(find.text('Go'));
      await tester.pumpAndSettle();
      expect(result?.$1, fixture.at.add(const Duration(minutes: 1)));
      expect(tester.takeException(), null);
    },
  );
  testWidgets(
    'SSE and polling check permissions and versions without redownloading unchanged history',
    (tester) async {
      final api = HistoryApi();
      final store = HistoryStore(api, [
        'one',
      ], initialCursor: fixture.at.add(const Duration(seconds: 50)));
      addTearDown(api.dispose);
      addTearDown(store.dispose);
      store.startWatching();
      await tester.pump();
      await tester.pump();
      final pages = api.pageRequests;
      expect(position(store), 50000);
      api.feeds.single.controller.add('sync_required');
      await tester.pump();
      await tester.pump();
      await tester.pump(const Duration(seconds: 5));
      await tester.pump();
      expect(api.pageRequests, pages);
      store.stop();
      expect(api.feeds.single.closed, true);
      expect(store.sampleCount, 0);
    },
  );
  for (final width in [390.0, 1400.0]) {
    testWidgets(
      'history graphs scrub locally without shifting during updates at width $width',
      (tester) async {
        tester.view.physicalSize = Size(width, 1200);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        final api = HistoryApi(), prefs = fixture.preferences(HistoryApi());
        addTearDown(api.dispose);
        addTearDown(prefs.dispose);
        addTearDown(prefs.api.dispose);
        await tester.pumpWidget(
          MaterialApp(
            home: Scaffold(
              body: HistoryView(
                api: api,
                ids: const ['one'],
                preferences: prefs,
                changeSelection: (_) {},
              ),
            ),
          ),
        );
        await tester.pump();
        await tester.pump();
        await tester.pump();
        final scroll = tester
            .state<ScrollableState>(find.byType(Scrollable).first)
            .position;
        scroll.jumpTo(600.0.clamp(0, scroll.maxScrollExtent));
        await tester.pump();
        final graph = find.byKey(const ValueKey('history-graph-speed'));
        expect(graph, findsOneWidget);
        final before = tester.getTopLeft(graph),
            pixels = scroll.pixels,
            requests = api.requests.length;
        final chart = find.descendant(
          of: graph,
          matching: find.byType(TelemetryChart),
        );
        tester.widget<TelemetryChart>(chart).onSeek!(
          fixture.at.add(const Duration(seconds: 30)),
        );
        await tester.pump();
        expect(api.requests.length, requests);
        expect(tester.getTopLeft(graph), before);
        expect(scroll.pixels, pixels);
        final pending = Completer<Json>();
        api.pendingManifest = pending;
        api.feeds.single.controller.add('sync_required');
        await tester.pump();
        expect(tester.getTopLeft(graph), before);
        expect(scroll.pixels, pixels);
        pending.complete(api.manifest(['one']));
        await tester.pump();
        await tester.pumpWidget(const SizedBox());
        expect(tester.takeException(), null);
      },
    );
  }
  test(
    'batch request limits fail explicitly without publishing partial data',
    () async {
      final api = HistoryApi()..ranges['one'] = (0, 1001 * 86400000);
      api.raw['one'] = {'atlas': [], 'heart_rate': [], 'motion': []};
      final store = state(api);
      await store.refresh();
      expect(store.error, contains('browser loading limit'));
      expect(store.snapshot, null);
      expect(store.sampleCount, 0);
      expect(api.pageRequests, 1000);
    },
  );
  testWidgets(
    'chart tapping and horizontal dragging seek through the full recorded range',
    (tester) async {
      DateTime? at;
      final data = fixture.chart('speed', fixture.at);
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SizedBox(
              width: 500,
              child: TelemetryChart(
                series: {'one': data},
                colors: const {'one': Colors.blue},
                names: const {'one': 'Synthetic'},
                metric: 'speed',
                speedUnit: 'kmh',
                unit: 'km/h',
                onSeek: (time) => at = time,
              ),
            ),
          ),
        ),
      );
      final canvas = find
          .descendant(
            of: find.byType(TelemetryChart),
            matching: find.byType(CustomPaint),
          )
          .first;
      final rect = tester.getRect(canvas), width = rect.width - 66;
      await tester.tapAt(Offset(rect.left + 54 + width / 2, rect.center.dy));
      expect(at, fixture.at.subtract(const Duration(seconds: 150)));
      await tester.dragFrom(
        Offset(rect.left + 54, rect.center.dy),
        Offset(width, 0),
      );
      expect(at!.difference(fixture.at).inMilliseconds.abs(), lessThan(1000));
    },
  );
  testWidgets(
    'history chart configuration explains the full range without a live-window dropdown',
    (tester) async {
      final api = HistoryApi(), preferences = fixture.preferences(HistoryApi());
      addTearDown(api.dispose);
      addTearDown(preferences.dispose);
      addTearDown(preferences.api.dispose);
      final chart =
          (layoutFixture('telemetry_history_single')['document']['widgets']
                  as List)
              .cast<Json>()
              .firstWhere((widget) => widget['type'] == 'time_chart');
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: WidgetConfiguration(
              widget: chart,
              preferences: preferences,
              history: true,
            ),
          ),
        ),
      );
      expect(find.text('Time window'), findsNothing);
      expect(
        find.text('History charts show the full recorded range.'),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets('status messages and loading indicators keep fixed geometry', (
    tester,
  ) async {
    final state = ValueNotifier<(String?, bool)>((null, false));
    addTearDown(state.dispose);
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: ValueListenableBuilder(
            valueListenable: state,
            builder: (_, value, _) => Column(
              children: [
                TelemetryStatus(
                  transport: 'Connected',
                  busy: value.$2,
                  notice: value.$1,
                  retry: () {},
                ),
                const SizedBox(key: ValueKey('plot'), height: 100, width: 100),
              ],
            ),
          ),
        ),
      ),
    );
    final before = tester.getTopLeft(find.byKey(const ValueKey('plot')));
    state.value = (
      'A new update has arrived and this long message should not move the chart.',
      true,
    );
    await tester.pump();
    expect(tester.getTopLeft(find.byKey(const ValueKey('plot'))), before);
    state.value = (null, false);
    await tester.pump();
    expect(tester.getTopLeft(find.byKey(const ValueKey('plot'))), before);
  });
}
