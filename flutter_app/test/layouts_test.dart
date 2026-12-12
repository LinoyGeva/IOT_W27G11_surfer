import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/layout_model.dart';
import 'package:aerovision_dashboard/layout_store.dart';
import 'package:aerovision_dashboard/layout_surface.dart';
import 'package:aerovision_dashboard/layout_preview.dart';
import 'package:aerovision_dashboard/preferences.dart';

import 'layout_fixture.dart';

class FakeAuth extends Fake implements FirebaseAuth {}

class LayoutApi extends DashboardApi {
  LayoutApi() : super(FakeAuth());
  final saved = <String, Json>{};
  final writes = <Json>[];
  bool fail = false;
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    final context = Uri.parse(path).pathSegments[1];
    final current = saved.putIfAbsent(context, () => layoutFixture(context));
    if (method == 'GET') return copyJson(current);
    writes.add(copyJson(body!));
    if (fail) throw const ApiException('Synthetic save failed.');
    if (body['expected_revision'] != current['revision']) {
      throw const ApiException('Layout changed elsewhere.', status: 409);
    }
    final next = {
      ...current,
      'revision': current['revision'] + 1,
      'document': copyJson(body['document'] as Json),
    };
    saved[context] = next;
    return copyJson(next);
  }
}

PreferencesStore prefs(LayoutApi api) => PreferencesStore(api)
  ..accept({
    'settings': {
      'data_preferences': {
        'default_metrics': ['speed', 'heart_rate'],
        'precision_by_metric': {'speed': 2},
        'recent_window_minutes': 5,
      },
    },
    'options': {
      'metrics': {
        'speed': {
          'label': 'Speed',
          'display_units': ['mps', 'knt', 'kmh'],
        },
        'heart_rate': {
          'label': 'Heart rate',
          'display_units': ['bpm'],
        },
        'heel': {
          'label': 'Heel',
          'display_units': ['deg'],
        },
        'trim': {
          'label': 'Trim',
          'display_units': ['deg'],
        },
        'heading': {
          'label': 'Heading',
          'display_units': ['deg'],
        },
        'cog': {
          'label': 'COG',
          'display_units': ['deg'],
        },
      },
      'log_columns': {
        'occurred_at': 'Occurred time',
        'uploaded_at': 'Upload time',
        'level': 'Level',
        'component': 'Component',
        'producer_id': 'Producer',
        'event_code': 'Event code',
        'session_id': 'Session',
        'message': 'Message',
      },
    },
  });
Future<LayoutStore> setup() async {
  final api = LayoutApi(), preferences = prefs(api);
  final store = LayoutStore(api, 'telemetry_live_single', preferences);
  addTearDown(store.dispose);
  addTearDown(preferences.dispose);
  addTearDown(api.dispose);
  await store.load();
  store.begin();
  return store;
}

Json cell(LayoutStore store, String id, String size) => arrangement(
  store.document,
  store.catalog,
  size,
).firstWhere((c) => c['widget_id'] == id);
Future<void> click(WidgetTester tester, Finder finder) async {
  await tester.ensureVisible(finder);
  await tester.pumpAndSettle();
  await tester.tap(finder);
  await tester.pumpAndSettle();
}

Future<GlobalKey<LayoutSurfaceState>> mount(
  WidgetTester tester,
  LayoutApi api, {
  String context = 'telemetry_history_single',
}) async {
  final preferences = prefs(api), key = GlobalKey<LayoutSurfaceState>();
  addTearDown(preferences.dispose);
  addTearDown(api.dispose);
  await tester.pumpWidget(
    MaterialApp(
      home: Scaffold(
        body: SingleChildScrollView(
          child: LayoutSurface(
            key: key,
            api: api,
            screenContext: context,
            preferences: preferences,
            render: layoutPlaceholder,
          ),
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return key;
}

void main() {
  test('moving/resizing pushes collisions, preserves other breakpoints and rejects invalid drops', () async {
    final store = await setup();
    final before = copyJson(store.document['arrangements'] as Json);
    expect(store.move('speed-card', 'wide', {'w': 4}), true);
    final wide = arrangement(store.document, store.catalog, 'wide');
    for (var i = 0; i < wide.length; i++) {
      expect(wide.skip(i + 1).any((other) => overlaps(wide[i], other)), false);
    }
    expect(store.document['arrangements']['medium'], before['medium']);
    expect(store.document['arrangements']['narrow'], before['narrow']);
    final valid = copyJson(store.document);
    expect(store.move('speed-card', 'wide', {'x': 12}), false);
    expect(store.document, valid);
  });
  test('missing breakpoint derivation is deterministic and retains widget identity', () async {
    final store = await setup();
    (store.draft!['arrangements'] as Json).remove('narrow');
    final one = arrangement(store.document, store.catalog, 'narrow'),
        two = arrangement(store.document, store.catalog, 'narrow');
    expect(one, two);
    expect(
      one.map((c) => c['widget_id']).toSet(),
      (store.document['widgets'] as List).map((w) => w['widget_id']).toSet(),
    );
  });
  test('duplicate/remove/undo preserve widget settings and later edits; Cancel writes nothing', () async {
    final store = await setup();
    final original = copyJson(
      (store.document['widgets'] as List).first as Json,
    );
    store.add('metric_card', 'wide', duplicate: original);
    final duplicate = (store.document['widgets'] as List).last as Json;
    expect(duplicate['widget_id'], isNot(original['widget_id']));
    expect(duplicate['settings'], original['settings']);
    store.remove('heart-rate-card');
    store.configure('speed-card', {
      ...original['settings'] as Json,
      'title': 'My speed',
    });
    store.undo();
    expect((store.document['widgets'] as List).length, 8);
    expect(
      (store.document['widgets'] as List).first['settings']['title'],
      'My speed',
    );
    store.cancel();
    expect(store.editing, false);
    expect((store.api as LayoutApi).writes, isEmpty);
  });
  test(
    'new widgets copy defaults without changing explicit saved widget settings',
    () async {
      final store = await setup();
      store.add('metric_card', 'wide');
      final added = (store.document['widgets'] as List).last as Json;
      expect(added['settings']['precision'], 2);
      store
              .preferences
              .saved['data_preferences']['precision_by_metric']['speed'] =
          0;
      expect(added['settings']['precision'], 2);
      store.add('time_chart', 'wide');
      expect(
        (store.document['widgets'] as List).last['settings']['window_minutes'],
        5,
      );
    },
  );
  test('failed/conflicting writes preserve the entire draft; retry compares the reviewed revision', () async {
    final store = await setup(), api = store.api as LayoutApi;
    store.add('map_placeholder', 'wide');
    final draft = copyJson(store.document);
    api.fail = true;
    await store.save();
    expect(store.document, draft);
    expect(store.editing, true);
    api.fail = false;
    api.saved[store.context]!['revision'] = 1;
    await store.save();
    expect(store.conflict, true);
    expect(store.document, draft);
    await store.save(expected: 1);
    expect(store.saved!['revision'], 2);
    expect(store.editing, false);
  });
  for (final roleContext in [
    'telemetry_history_single',
    'telemetry_live_multi',
    'admin_logs_live',
  ]) {
    for (final width in [390.0, 834.0, 1440.0]) {
      testWidgets('$roleContext layout edits fit ${width.toInt()} px', (
        tester,
      ) async {
        tester.view.physicalSize = Size(width, 1000);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        final key = await mount(tester, LayoutApi(), context: roleContext);
        await click(tester, find.text('Edit screen'));
        expect(
          find.textContaining('Editing · ${breakpoint(width)}'),
          findsOneWidget,
        );
        await click(tester, find.text('Add widget'));
        await tester.enterText(find.byType(TextField), 'Map');
        await tester.pumpAndSettle();
        expect(
          find.text('Map placeholder'),
          roleContext.startsWith('admin') ? findsNothing : findsOneWidget,
        );
        if (!roleContext.startsWith('admin')) {
          await click(tester, find.text('Map placeholder'));
          expect(
            (key.currentState!.store.document['widgets'] as List).last['type'],
            'map_placeholder',
          );
        } else {
          await click(tester, find.widgetWithText(TextButton, 'Cancel'));
        }
        expect(tester.takeException(), isNull);
      });
    }
  }
  testWidgets('remove has five-second Undo and reset requires confirmation', (
    tester,
  ) async {
    final key = await mount(tester, LayoutApi());
    await click(tester, find.text('Edit screen'));
    await click(tester, find.byTooltip('Widget menu Speed'));
    await click(tester, find.text('Remove'));
    expect(key.currentState!.store.canUndo, true);
    await click(tester, find.text('Undo remove'));
    expect((key.currentState!.store.document['widgets'] as List).length, 7);
    await click(tester, find.byTooltip('Widget menu Speed'));
    await click(tester, find.text('Remove'));
    await tester.pump(const Duration(seconds: 6));
    expect(key.currentState!.store.canUndo, false);
    await click(tester, find.text('Reset screen'));
    await click(tester, find.widgetWithText(TextButton, 'Cancel'));
    expect((key.currentState!.store.document['widgets'] as List).length, 6);
    await click(tester, find.text('Reset screen'));
    await click(tester, find.text('Confirm'));
    expect((key.currentState!.store.document['widgets'] as List).length, 7);
  });
  testWidgets(
    'configuration is local until Save, supports unit defaults and is restored by Cancel',
    (tester) async {
      final api = LayoutApi();
      final key = await mount(tester, api);
      await click(tester, find.text('Edit screen'));
      await click(tester, find.byTooltip('Widget menu Speed'));
      await click(tester, find.text('Configure'));
      await tester.enterText(find.byType(TextField), 'Synthetic speed');
      await click(tester, find.byKey(const ValueKey('Unit override-')));
      await click(tester, find.text('knt').last);
      await click(tester, find.byKey(const ValueKey('Unit override-knt')));
      await click(tester, find.text('Use my default').last);

      await click(tester, find.text('Apply to draft'));
      expect(key.currentState!.store.dirty, true);
      expect(
        (key.currentState!.store.document['widgets'] as List)
            .first['settings']['unit'],
        isNull,
      );
      expect(api.writes, isEmpty);
      await click(tester, find.text('Cancel layout'));
      await click(tester, find.text('Confirm'));
      expect(
        (key.currentState!.store.document['widgets'] as List)
            .first['settings']['title'],
        'Speed',
      );
    },
  );
  testWidgets(
    'Escape cancels an active drag without altering its saved position',
    (tester) async {
      final key = await mount(tester, LayoutApi());
      await click(tester, find.text('Edit screen'));
      final before = copyJson(key.currentState!.store.document);
      final handle = find.byTooltip('Drag Speed');
      await tester.ensureVisible(handle);
      await tester.pumpAndSettle();
      final gesture = await tester.startGesture(tester.getCenter(handle));
      await gesture.moveBy(const Offset(50, 70));
      await tester.pump();
      await tester.sendKeyEvent(LogicalKeyboardKey.escape);
      await tester.pump();
      await gesture.up();
      await tester.pumpAndSettle();
      expect(key.currentState!.store.document, before);
      expect(tester.takeException(), isNull);
    },
  );
  testWidgets(
    'dragging snaps to the grid and Save commits its new arrangement',
    (tester) async {
      tester.view.physicalSize = const Size(1440, 1000);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final api = LayoutApi();
      final key = await mount(tester, api);
      await click(tester, find.text('Edit screen'));
      final handle = find.byTooltip('Drag Speed');
      await tester.ensureVisible(handle);
      await tester.pumpAndSettle();
      final before = copyJson(
        key.currentState!.store.document['arrangements'] as Json,
      );
      await tester.drag(handle, const Offset(240, 152));
      await tester.pumpAndSettle();
      expect(cell(key.currentState!.store, 'speed-card', 'wide')['x'], 2);
      expect(cell(key.currentState!.store, 'speed-card', 'wide')['y'], 2);
      expect(
        key.currentState!.store.document['arrangements']['narrow'],
        before['narrow'],
      );
      await click(tester, find.text('Save layout'));
      expect(key.currentState!.store.saved!['revision'], 1);
      expect(find.text('Layout saved.'), findsOneWidget);
    },
  );
  testWidgets('a conflict can be reviewed/retried or explicitly reloaded', (
    tester,
  ) async {
    final api = LayoutApi();
    final key = await mount(tester, api);
    await click(tester, find.text('Edit screen'));
    key.currentState!.store.add('map_placeholder', 'medium');
    await tester.pumpAndSettle();
    api.saved['telemetry_history_single']!['revision'] = 1;
    await click(tester, find.text('Save layout'));
    expect(find.text('Review and retry'), findsOneWidget);
    await click(tester, find.text('Review and retry'));
    expect(find.text('Review layout conflict'), findsOneWidget);
    await click(tester, find.text('Confirm'));
    expect(api.writes.last['expected_revision'], 1);
    expect(key.currentState!.store.saved!['revision'], 2);
    await click(tester, find.text('Edit screen'));
    key.currentState!.store.remove('speed-card');
    await tester.pumpAndSettle();
    api.saved['telemetry_history_single']!['revision'] = 3;
    await click(tester, find.text('Save layout'));
    await click(tester, find.text('Reload saved layout'));
    expect(key.currentState!.store.editing, false);
    expect((key.currentState!.store.document['widgets'] as List).length, 8);
  });
  testWidgets('leaving a history editor requires a discard decision', (
    tester,
  ) async {
    final api = LayoutApi(), preferences = prefs(LayoutApi());
    addTearDown(api.dispose);
    addTearDown(preferences.api.dispose);
    addTearDown(preferences.dispose);
    await tester.pumpWidget(
      MaterialApp(
        home: Builder(
          builder: (context) => Scaffold(
            body: TextButton(
              onPressed: () => Navigator.push(
                context,
                MaterialPageRoute<void>(
                  builder: (_) => LayoutPreviewPage(
                    api: api,
                    preferences: preferences,
                    screenContext: 'telemetry_history_single',
                    editing: true,
                  ),
                ),
              ),
              child: const Text('Open editor'),
            ),
          ),
        ),
      ),
    );
    await click(tester, find.text('Open editor'));
    await click(tester, find.text('Add widget'));
    await click(tester, find.text('Map placeholder'));
    await click(tester, find.byTooltip('Back'));
    expect(find.text('Discard layout changes?'), findsOneWidget);
    await click(tester, find.widgetWithText(TextButton, 'Cancel'));
    expect(find.text('Save layout'), findsOneWidget);
    await click(tester, find.byTooltip('Back'));
    await click(tester, find.text('Confirm'));
    expect(find.text('Open editor'), findsOneWidget);
    expect(api.writes, isEmpty);
  });
}
