// Synthetic playback only; backend tests independently enforce data access.
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/history_store.dart';
import 'package:aerovision_dashboard/history_view.dart';
import 'package:aerovision_dashboard/playback_time.dart';

import 'telemetry_fixture.dart' as fixture;

class HistoryApi extends fixture.LiveApi {
  final ranges = <String, (int, int)>{
    'one': (0, 120000),
    'two': (30000, 90000),
  };
  Completer<Json>? pending;
  bool empty = false;
  bool shortRange = false;
  int stepDelta = 1000;
  Json result(List<String> ids, DateTime cursor) => {
    'as_of': cursor.toIso8601String(),
    'common_start': fixture.at
        .add(
          Duration(
            milliseconds: ids
                .map((id) => ranges[id]!.$1)
                .reduce((a, b) => a > b ? a : b),
          ),
        )
        .toIso8601String(),
    'common_end': shortRange
        ? fixture.at.add(const Duration(microseconds: 500)).toIso8601String()
        : fixture.at
              .add(
                Duration(
                  milliseconds: ids
                      .map((id) => ranges[id]!.$2)
                      .reduce((a, b) => a < b ? a : b),
                ),
              )
              .toIso8601String(),
    'stream_policy': fixture.policy,
    'items': [
      for (final id in ids)
        {
          'metadata': fixture.metadata(id)
            ..['session']['ended_at'] = fixture.at
                .add(Duration(milliseconds: ranges[id]!.$2))
                .toIso8601String(),
          'latest': fixture.latest(speed, cursor),
        },
    ],
  };
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    final uri = Uri.parse(path);
    if (!uri.path.startsWith('/history/') && !uri.path.endsWith('/series')) {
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
    if (empty) {
      throw const ApiException(
        'No common time range.',
        status: 422,
        code: 'NO_COMMON_RANGE',
      );
    }
    if (uri.path.endsWith('/series')) {
      if (brokenCharts.contains(ids.first)) {
        throw const ApiException('Chart unavailable.', status: 500);
      }
      return fixture.chart(uri.queryParameters['metric']!, time)
        ..['from'] = uri.queryParameters['from']
        ..['to'] = uri.queryParameters['to'];
    }
    final start = fixture.at.add(
      Duration(
        milliseconds: ids
            .map((id) => ranges[id]!.$1)
            .reduce((a, b) => a > b ? a : b),
      ),
    );
    final cursor = DateTime.parse(
      uri.queryParameters['at'] ?? start.toIso8601String(),
    );
    if (uri.path.endsWith('/step')) {
      return {
        'at': cursor
            .add(
              Duration(
                milliseconds: uri.queryParameters['direction'] == 'next'
                    ? stepDelta
                    : -stepDelta,
              ),
            )
            .toIso8601String(),
        'moved': true,
        'stream': 'atlas',
      };
    }
    if (pending != null) {
      final waiting = pending!;
      pending = null;
      return waiting.future;
    }
    return result(ids, cursor);
  }
}

HistoryStore state(
  HistoryApi api, {
  List<String> ids = const ['one'],
  DateTime? initialCursor,
  Duration Function()? elapsed,
}) {
  final store = HistoryStore(
    api,
    ids,
    initialCursor: initialCursor,
    elapsed: elapsed,
  )..active = true;
  addTearDown(store.dispose);
  addTearDown(api.dispose);
  return store;
}

int position(HistoryStore store) =>
    store.cursor!.difference(fixture.at).inMilliseconds;
void main() {
  test('one committed cursor positions all selected snapshots', () async {
    final api = HistoryApi();
    final store = state(api);
    await store.refresh();
    await store.seek(fixture.at.add(const Duration(seconds: 20)));
    expect(position(store), 20000);
    expect(store.snapshot!['as_of'], store.cursor!.toIso8601String());
    expect(
      store.snapshot!['items'][0]['latest']['as_of'],
      store.snapshot!['as_of'],
    );
  });
  test('slower requests cannot replace a newer seek or its charts', () async {
    final api = HistoryApi(), delayed = Completer<Json>();
    final store = state(api);
    await store.refresh();
    api.pending = delayed;
    final old = store.seek(fixture.at.add(const Duration(seconds: 10)));
    await Future<void>.delayed(Duration.zero);
    await store.seek(fixture.at.add(const Duration(seconds: 40)));
    delayed.complete(
      api.result(['one'], fixture.at.add(const Duration(seconds: 10))),
    );
    await old;
    expect(position(store), 40000);
    expect(store.loading, false);
  });
  test('monotonic elapsed time determines progress independently of tick frequency', () async {
    var elapsed = Duration.zero;
    final store = state(HistoryApi(), elapsed: () => elapsed);
    await store.refresh();
    store.play();
    elapsed = const Duration(milliseconds: 12500);
    await store.tick();
    expect(position(store), 12500);
    elapsed = const Duration(seconds: 20);
    await store.tick();
    expect(position(store), 20000);
    store.pause();
    elapsed = const Duration(seconds: 50);
    await store.tick();
    expect(position(store), 20000);
  });
  test(
    'all supported playback rates reanchor without moving the committed time',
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
      store.setRate(999);
      expect(store.rate, 4);
    },
  );
  test('playback pauses exactly at the inclusive range endpoint', () async {
    var elapsed = Duration.zero;
    final store = state(HistoryApi(), elapsed: () => elapsed);
    await store.refresh();
    store.play();
    elapsed = const Duration(minutes: 3);
    await store.tick();
    expect(position(store), 120000);
    expect(store.playing, false);
  });
  test('seeks and ten-second jumps clamp within the active range', () async {
    final store = state(HistoryApi());
    await store.refresh();
    await store.jump(-10);
    expect(position(store), 0);
    await store.jump(10);
    expect(position(store), 10000);
    await store.seek(fixture.at.add(const Duration(hours: 1)));
    expect(position(store), 120000);
  });
  test(
    'positive segments loop by elapsed time; reset restores full common range',
    () async {
      var elapsed = Duration.zero;
      final store = state(HistoryApi(), elapsed: () => elapsed);
      await store.refresh();
      store.setSegment(
        fixture.at.add(const Duration(seconds: 10)),
        fixture.at.add(const Duration(seconds: 20)),
      );
      await Future<void>.delayed(Duration.zero);
      expect(position(store), 10000);
      store.loop = true;
      store.play();
      elapsed = const Duration(seconds: 35);
      await store.tick();
      expect(position(store), 15000);
      expect(store.playing, true);
      store.resetRange();
      expect(store.loop, false);
      expect(store.start, fixture.at);
      expect(position(store), 15000);
      expect(
        () => store.setSegment(fixture.at, fixture.at),
        throwsFormatException,
      );
      expect(
        () => store.setSegment(
          fixture.at.subtract(const Duration(seconds: 1)),
          fixture.at,
        ),
        throwsFormatException,
      );
    },
  );
  test(
    'changing the selected set keeps the cursor if it is still in overlap',
    () async {
      final api = HistoryApi();
      final store = state(api);
      await store.refresh();
      await store.seek(fixture.at.add(const Duration(seconds: 50)));
      store.ids.add('two');
      await store.refresh();
      expect(position(store), 50000);
      expect(store.commonStart, fixture.at.add(const Duration(seconds: 30)));
      await store.remove('two');
      expect(position(store), 50000);
      await store.remove('one');
      expect(store.ids, isEmpty);
      expect(store.snapshot, null);
      expect(store.active, false);
    },
  );
  test('changing overlap clamps only an out-of-range cursor', () async {
    final store = state(HistoryApi());
    await store.refresh();
    store.ids.add('two');
    await store.refresh();
    expect(position(store), 30000);
  });
  test('chart windows are bounded, shared across widgets and invalidated on refresh', () async {
    final api = HistoryApi();
    final store = state(api);
    await store.refresh();
    await store.setCharts([
      {
        'metric': 'speed',
        'minutes': 1,
        'ids': ['one'],
      },
      {
        'metric': 'speed',
        'minutes': 1,
        'ids': ['one'],
      },
    ]);
    final source = store.api as HistoryApi;
    expect(source.requests.where((path) => path.contains('/series')).length, 1);
    await store.seek(fixture.at.add(const Duration(seconds: 10)));
    expect(source.requests.where((path) => path.contains('/series')).length, 1);
    await store.seek(fixture.at.add(const Duration(seconds: 61)));
    expect(store.charts.length, 1);
    expect(
      DateTime.parse(store.charts.values.single['from'] as String),
      fixture.at.add(const Duration(seconds: 60)),
    );
    await store.refresh();
    expect(source.requests.where((path) => path.contains('/series')).length, 3);
  });
  test(
    'refresh preserves playback time and replaces late changed values',
    () async {
      final api = HistoryApi();
      final store = state(api);
      await store.refresh();
      await store.seek(fixture.at.add(const Duration(seconds: 50)));
      (store.api as HistoryApi).speed = 8;
      await store.refresh();
      expect(position(store), 50000);
      expect(
        store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
        8,
      );
    },
  );
  test(
    'access loss clears all data and removes only unavailable sessions',
    () async {
      final api = HistoryApi();
      final store = state(api, ids: ['one', 'two']);
      await store.refresh();
      (store.api as HistoryApi).denied.add('two');
      await store.refresh();
      await Future<void>.delayed(Duration.zero);
      expect(store.ids, ['one']);
      expect(store.charts, isEmpty);
      (store.api as HistoryApi).disabled = true;
      await store.refresh();
      expect(store.ids, isEmpty);
      expect(store.snapshot, null);
    },
  );
  test('stopping cancels watchers and rejects in-flight responses', () async {
    final api = HistoryApi();
    final store = state(api);
    await store.refresh();
    final pending = Completer<Json>();
    (store.api as HistoryApi).pending = pending;
    final request = store.seek(fixture.at.add(const Duration(seconds: 10)));
    store.stop();
    pending.complete(api.result(['one'], fixture.at));
    await request;
    expect(store.snapshot, null);
    expect(store.playing, false);
  });
  test('sample controls pause and use the focused surfer', () async {
    final api = HistoryApi();
    final store = state(api, ids: ['one', 'two']);
    store.focus = 'two';
    await store.refresh();
    store.play();
    await store.step('next');
    expect(position(store), 31000);
    expect(store.playing, false);
    expect(
      (store.api as HistoryApi).requests.lastWhere(
        (path) => path.startsWith('/history/step'),
      ),
      contains('focus=two'),
    );
  });
  test(
    'empty overlap is reported without retaining cached measurements',
    () async {
      final api = HistoryApi();
      final store = state(api);
      await store.refresh();
      (store.api as HistoryApi).empty = true;
      await store.refresh();
      expect(store.snapshot, null);
      expect(store.error, contains('common time range'));
    },
  );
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
    'history reconnect and polling reload buffered data at the retained cursor',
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
      expect(position(store), 50000);
      api.speed = 7;
      api.feeds.single.connection.value = 'Reconnecting';
      api.feeds.single.controller.add('sync_required');
      await tester.pump();
      await tester.pump();
      expect(position(store), 50000);
      expect(
        store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
        7,
      );
      api.speed = 9;
      await tester.pump(const Duration(seconds: 5));
      await tester.pump();
      expect(
        store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
        9,
      );
      store.stop();
      expect(api.feeds.single.closed, true);
      expect(store.snapshot, null);
      store.startWatching();
      await tester.pump();
      await tester.pump();
      expect(position(store), 50000);
      expect(api.feeds.length, 2);
      store.stop();
    },
  );
  test('a segment pauses at its own endpoint unless loop is enabled', () async {
    var elapsed = Duration.zero;
    final store = state(HistoryApi(), elapsed: () => elapsed);
    await store.refresh();
    store.setSegment(
      fixture.at.add(const Duration(seconds: 10)),
      fixture.at.add(const Duration(seconds: 20)),
    );
    await Future<void>.delayed(Duration.zero);
    store.play();
    elapsed = const Duration(seconds: 20);
    await store.tick();
    expect(position(store), 20000);
    expect(store.playing, false);
  });
  test('rate changes and pause supersede an in-flight playback tick', () async {
    var elapsed = Duration.zero;
    final api = HistoryApi(), pending = Completer<Json>();
    final store = state(api, elapsed: () => elapsed);
    await store.refresh();
    store.play();
    api.pending = pending;
    elapsed = const Duration(seconds: 10);
    final old = store.tick();
    store.setRate(4);
    elapsed = const Duration(seconds: 11);
    await store.tick();
    expect(position(store), 4000);
    pending.complete(
      api.result(['one'], fixture.at.add(const Duration(seconds: 10))),
    );
    await old;
    expect(position(store), 4000);
    final paused = Completer<Json>();
    api.pending = paused;
    elapsed = const Duration(seconds: 12);
    final last = store.tick();
    store.pause();
    paused.complete(
      api.result(['one'], fixture.at.add(const Duration(seconds: 8))),
    );
    await last;
    expect(position(store), 4000);
    expect(store.playing, false);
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
  test(
    'a positive sub-millisecond range does not produce invalid chart bounds',
    () async {
      final api = HistoryApi()..shortRange = true;
      final store = state(api);
      await store.refresh();
      await store.setCharts([
        {
          'metric': 'speed',
          'minutes': 1,
          'ids': ['one'],
        },
      ]);
      expect(store.error, null);
      expect(store.charts.length, 1);
      expect(
        store.charts.values.single['to'],
        fixture.at.add(const Duration(microseconds: 500)).toIso8601String(),
      );
    },
  );
  for (final width in [390.0, 1400.0]) {
    testWidgets('playback controls, timeline and layouts at width $width', (
      tester,
    ) async {
      tester.view.physicalSize = Size(width, 1000);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final api = HistoryApi(), prefs = fixture.preferences(HistoryApi());
      addTearDown(api.dispose);
      addTearDown(prefs.dispose);
      addTearDown(prefs.api.dispose);
      DateTime? selectedTime;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: HistoryView(
              api: api,
              ids: const ['one'],
              preferences: prefs,
              changeSelection: (time) => selectedTime = time,
            ),
          ),
        ),
      );
      await tester.pump();
      await tester.pump();
      await tester.pump();
      expect(find.text('Historical playback'), findsOneWidget);
      expect(find.byKey(const Key('playback-timeline')), findsOneWidget);
      await fixture.click(tester, find.text('Forward 10 s'));
      await tester.pump();
      final scroll = tester
          .state<ScrollableState>(find.byType(Scrollable).first)
          .position;
      scroll.jumpTo(0);
      await tester.pump();
      expect(
        tester.widget<Slider>(find.byKey(const Key('playback-timeline'))).value,
        10000,
      );
      scroll.jumpTo(800.0.clamp(0.0, scroll.maxScrollExtent));
      await tester.pump();
      expect(find.text('Edit screen'), findsOneWidget);
      scroll.jumpTo(0);
      await tester.pump();
      await fixture.click(tester, find.text('Change selection'));
      expect(selectedTime, fixture.at.add(const Duration(seconds: 10)));
      expect(tester.takeException(), null);
      await tester.pumpWidget(const SizedBox());
    });
  }
}
