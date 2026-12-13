// Synthetic live state only. Emulator tests independently enforce authorization.
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/live_store.dart';
import 'package:aerovision_dashboard/live_view.dart';
import 'package:aerovision_dashboard/telemetry_values.dart';

import 'layout_fixture.dart';
import 'telemetry_fixture.dart';

LiveStore state(LiveApi api, {List<String> ids = const ['one']}) {
  final store = LiveStore(api, ids, clock: () => api.time)..active = true;
  addTearDown(store.dispose);
  addTearDown(api.dispose);
  return store;
}

Future<void> mount(
  WidgetTester tester,
  LiveApi api, {
  List<String> ids = const ['one'],
  ValueChanged<String>? history,
}) async {
  final prefs = preferences(api);
  addTearDown(prefs.dispose);
  addTearDown(api.dispose);
  await tester.pumpWidget(
    MaterialApp(
      home: Scaffold(
        body: LiveView(
          api: api,
          ids: ids,
          preferences: prefs,
          changeSelection: () {},
          openHistory: history ?? (_) {},
        ),
      ),
    ),
  );
  await tester.pump();
  await tester.pump();
}

void main() {
  test('units, wrapped raw angles, missing and zero remain distinct', () {
    final api = LiveApi();
    final prefs = preferences(api);
    addTearDown(api.dispose);
    addTearDown(prefs.dispose);
    final speed = latest(0, at)['metrics']['speed'] as Json;
    expect(formattedReading(speed, 'speed', prefs), '0.0');
    expect(
      formattedReading(
        {...speed, 'value': null, 'availability': 'missing'},
        'speed',
        prefs,
      ),
      '—',
    );
    expect(displayValue(1, 'speed', 'kmh'), 3.6);
    expect(displayValue(1, 'speed', 'knt'), closeTo(3600 / 1852, 1e-10));
    expect(displayValue(1, 'speed', 'mps'), 1);
    expect(displayValue(190, 'heel', 'kmh'), -170);
    expect(displayValue(-181, 'trim', 'kmh'), 179);
    final info = {'observed_at': at.toIso8601String()};
    expect(
      freshness(info, policy['atlas']!, at.add(const Duration(seconds: 5))),
      'fresh',
    );
    expect(
      freshness(info, policy['atlas']!, at.add(const Duration(seconds: 6))),
      'delayed',
    );
    expect(
      freshness(info, policy['atlas']!, at.add(const Duration(seconds: 16))),
      'stale',
    );
    expect(
      freshness(
        info,
        policy['atlas']!,
        at.subtract(const Duration(seconds: 6)),
      ),
      'timing issue',
    );
  });
  test(
    'frozen values do not drift and Back to live recovers the whole window',
    () async {
      final api = LiveApi();
      final store = state(api);
      await store.refresh();
      store.freeze();
      api.speed = 8;
      api.time = at.add(const Duration(seconds: 30));
      await store.refresh();
      expect(
        store.display!['items'][0]['latest']['metrics']['speed']['value'],
        0,
      );
      expect(
        store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
        8,
      );
      expect(store.cursor, at);
      final before = api.requests.length;
      await store.resume();
      expect(store.frozen, false);
      expect(
        store.display!['items'][0]['latest']['metrics']['speed']['value'],
        8,
      );
      expect(
        api.requests.skip(before).any((s) => s.contains('/series?')),
        true,
      );
    },
  );
  test('permission revocation clears a frozen display and retains other authorized sessions', () async {
    final api = LiveApi();
    final store = state(api, ids: ['one', 'two']);
    await store.refresh();
    store.freeze();
    api.denied.add('one');
    await store.refresh();
    await Future<void>.delayed(Duration.zero);
    expect(store.ids, ['two']);
    expect(store.frozen, false);
    expect(store.display!['items'].length, 1);
    expect(
      store.display!['items'][0]['metadata']['session']['session_id'],
      'two',
    );
  });
  test(
    'an isolated chart error keeps other charts and latest metrics available',
    () async {
      final api = LiveApi()..brokenCharts.add('two');
      final store = state(api, ids: ['one', 'two']);
      await store.refresh();
      expect(store.charts.keys, ['one']);
      expect(store.chartErrors.keys, ['two']);
      expect(store.snapshot!['items'].length, 2);
      expect(store.current, false);
    },
  );
  test('stale responses cannot overwrite a newer configuration and stopped views discard private data', () async {
    final api = LiveApi();
    final store = state(api);
    final old = Completer<Json>();
    api.delayed = old;
    final pending = store.refresh();
    await store.configure(chartMetric: 'heart_rate');
    old.complete({
      'as_of': at.toIso8601String(),
      'items': [],
      'stream_policy': policy,
    });
    await pending;
    expect(store.snapshot!['items'], hasLength(1));
    expect(store.charts['one']!['metric'], 'heart_rate');
    store.stop();
    expect(store.snapshot, isNull);
    expect(store.displayCharts, isEmpty);
  });
  test('ended sessions do not stop other sessions and disabled accounts clear all cached values', () async {
    final api = LiveApi()..ended.add('one');
    final store = state(api, ids: ['one', 'two']);
    await store.refresh();
    expect(store.snapshot!['items'][0]['latest'], isNull);
    expect(store.charts.keys, ['two']);
    api.disabled = true;
    await store.refresh();
    expect(store.ids, isEmpty);
    expect(store.display, isNull);
  });
  testWidgets('SSE reconnect and polling both recover a fresh visible window', (
    tester,
  ) async {
    final api = LiveApi();
    final store = LiveStore(api, ['one'], clock: () => api.time);
    addTearDown(store.dispose);
    addTearDown(api.dispose);
    store.start();
    await tester.pump();
    await tester.pump();
    api.feeds.single.connection.value = 'Reconnecting';
    api.speed = 7;
    api.feeds.single.controller.add('sync_required');
    await tester.pump();
    await tester.pump();
    expect(
      store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
      7,
    );
    expect(api.requests.where((r) => r.contains('/series?')).length, 2);
    api.speed = 9;
    await tester.pump(const Duration(seconds: 5));
    await tester.pump();
    expect(
      store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
      9,
    );
    expect(store.transport, 'Connected · polling');
    store.stop();
    expect(api.feeds.single.closed, true);
  });
  test('repeated four-surfer refreshes replace bounded buffers instead of appending', () async {
    final api = LiveApi();
    final store = state(api, ids: ['one', 'two', 'three', 'four']);
    for (var i = 0; i < 30; i++) {
      api.speed = i.toDouble();
      await store.refresh();
    }
    expect(store.snapshot!['items'], hasLength(4));
    expect(store.charts.length, 4);
    expect(
      store.charts.values.every((s) => (s['buckets'] as List).length <= 300),
      true,
    );
    expect(
      store.snapshot!['items'][0]['latest']['metrics']['speed']['value'],
      29,
    );
  });
  for (final width in [390.0, 834.0, 1440.0]) {
    testWidgets(
      'four-surfer live view fits ${width.toInt()} px with compare/split and freeze',
      (tester) async {
        tester.view.physicalSize = Size(width, 1000);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        final api = LiveApi()..longNames = true;
        await mount(tester, api, ids: ['one', 'two', 'three', 'four']);
        expect(find.text('Live telemetry'), findsOneWidget);
        await click(tester, find.text('Freeze view'));
        expect(find.text('Back to live'), findsOneWidget);
        await click(tester, find.text('Back to live'));
        expect(find.text('Freeze view'), findsOneWidget);
        if (width >= 768) {
          await click(tester, find.text('Split'));
          expect(tester.takeException(), isNull);
        }
        await tester.pumpWidget(const SizedBox());
        await tester.pump();
        expect(api.feeds.every((f) => f.closed), true);
        expect(tester.takeException(), isNull);
      },
    );
  }
  testWidgets(
    'live layout loads explicit per-widget windows without changing settings',
    (tester) async {
      final api = LiveApi();
      await mount(tester, api);
      await tester.pump();
      await tester.pump();
      expect(find.text('Edit screen'), findsOneWidget);
      expect(api.writes, isEmpty);
      expect(
        api.requests.any(
          (path) => path.contains('/layouts/telemetry_live_single'),
        ),
        true,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'session-ended offers history and closing the view closes its subscription',
    (tester) async {
      String? opened;
      final api = LiveApi()..ended.add('one');
      await mount(tester, api, history: (id) => opened = id);
      await click(tester, find.text('Open history'));
      expect(opened, 'one');
      await tester.pumpWidget(const SizedBox());
      await tester.pump();
      expect(api.feeds.single.closed, true);
    },
  );
  test('multiple widget charts keep independent windows with bounded shared caches', () async {
    final api = LiveApi();
    final store = state(api, ids: ['one', 'two']);
    await store.setCharts([
      {
        'metric': 'speed',
        'minutes': 5,
        'ids': ['one', 'two'],
      },
      {
        'metric': 'speed',
        'minutes': 5,
        'ids': ['one'],
      },
      {
        'metric': 'heart_rate',
        'minutes': 1,
        'ids': ['two'],
      },
    ]);
    expect(
      api.requests.where((request) => request.contains('/series?')),
      hasLength(3),
    );
    expect(store.charts, hasLength(3));
    expect(
      store.charts.keys,
      contains(LiveStore.chartKey('two', 'heart_rate', 1)),
    );
    store.freeze();
    await store.setCharts([
      {
        'metric': 'speed',
        'minutes': 15,
        'ids': ['two'],
      },
    ]);
    expect(store.displayCharts, hasLength(3));
    await store.resume();
    expect(store.displayCharts.keys, [LiveStore.chartKey('two', 'speed', 15)]);
  });
  testWidgets(
    'missing logical slots do not redirect to another selected surfer',
    (tester) async {
      final api = LiveApi();
      api.layoutOverride =
          layoutFixture('telemetry_live_multi')['document'] as Json;
      (api.layoutOverride!['widgets'] as List).first['settings']['source'] =
          'slot_3';
      await mount(tester, api, ids: ['one', 'two']);
      await tester.pump();
      final speed = find.byKey(const ValueKey('cell-speed-card'));
      expect(
        find.descendant(of: speed, matching: find.text('Select a surfer')),
        findsOneWidget,
      );
      expect(
        find.descendant(of: speed, matching: find.text('Synthetic two')),
        findsNothing,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets('an invalid widget stays isolated from the rest of the layout', (
    tester,
  ) async {
    final api = LiveApi();
    api.layoutOverride =
        layoutFixture('telemetry_live_single')['document'] as Json;
    (api.layoutOverride!['widgets'] as List).first['settings']['metric'] =
        'unknown';
    await mount(tester, api);
    await tester.pump();
    await tester.pump();
    expect(
      find.textContaining('Unable to display this widget'),
      findsOneWidget,
    );
    expect(find.text('Live telemetry'), findsOneWidget);
    expect(find.byKey(const ValueKey('cell-heart-rate-card')), findsOneWidget);
    expect(tester.takeException(), isNull);
    await tester.pumpWidget(const SizedBox());
  });
}
