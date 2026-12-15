// Synthetic UI state; Firebase emulator tests independently verify authorization.
import 'dart:io';
import 'dart:convert';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/preferences.dart';
import 'package:aerovision_dashboard/settings.dart';
import 'package:aerovision_dashboard/shell.dart';

class FakeAuth extends Fake implements FirebaseAuth {}

final registry =
    jsonDecode(File('../contracts/metrics.json').readAsStringSync()) as Json;
final config = jsonDecode(
  File('../contracts/preferences.json').readAsStringSync(),
) as Json;
Json profile(String role) => {
  'user': {
    'user_id': 'synthetic-user',
    'display_name': 'Synthetic Coach',
    'user_type': role,
  },
  'email': 'synthetic@example.test',
  'email_verified': true,
};

class SettingsApi extends DashboardApi {
  SettingsApi(this.role) : super(FakeAuth());
  final String role;
  bool failSave = false;
  final writes = <Json>[];
  List<String> sharing = [];
  List<Json> savedLayouts = [];
  late Json settings = {
    'user_id': 'synthetic-user',
    'theme': 'light',
    'speed_unit': 'kmh',
    'timezone': 'Asia/Jerusalem',
    'revision': 0,
    'updated_at': '2026-12-12T08:00:00Z',
    'data_preferences': {
      'schema_version': 1,
      'default_metrics': [...config['default_metrics']],
      'precision_by_metric': copyJson(config['precision_by_metric'] as Json),
      'recent_window_minutes': 5,
      if (role == 'admin')
        'log_display': copyJson(config['log_defaults'] as Json),
    },
  };
  Json get response => {
    'settings': copyJson(settings),
    'options': {
      'metrics': registry['metrics'],
      'speed_units': config['speed_units'],
      'recent_windows': config['recent_windows'],
      'timezones': ['UTC', 'Asia/Jerusalem', 'Europe/London'],
      'contexts': config['contexts'],
      if (role == 'admin') 'log_columns': config['log_columns'],
      if (role == 'admin')
        'log_levels': config['log_defaults']['level_filters'],
    },
  };
  List<Json> get groups => [
    {
      'group': {
        'group_id': 'synthetic-group',
        'group_name': 'Synthetic training',
        'head_coach_user_id': role == 'coach'
            ? 'synthetic-user'
            : 'another-coach',
      },
      'membership': {
        'membership_status': 'approved',
        'user_type': role == 'surfer' ? 'surfer' : 'coach',
        'revision': 1,
      },
    },
  ];
  @override
  Future<List<Json>> list(String path) async => groups;
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    if (method == 'GET') {
      if (path.startsWith('/settings')) return response;
      if (path == '/layouts') return {'items': savedLayouts};
      if (path == '/sharing-jobs') return {'items': <Json>[]};
      if (path == '/sharing-defaults') {
        return {
          'group_ids': [...sharing],
          'settings_revision': settings['revision'],
        };
      }
    }
    if (path == '/settings' || path == '/sharing-defaults') {
      writes.add(copyJson(body!));
      if (failSave) throw const ApiException('Synthetic network failure.');
      final expected =
          body['expected_revision'] ?? body['expected_settings_revision'];
      if (expected != settings['revision']) {
        throw const ApiException(
          'Settings changed elsewhere.',
          status: 409,
          code: 'SETTINGS_CONFLICT',
        );
      }
      if (path == '/sharing-defaults') {
        sharing = (body['group_ids'] as List).cast<String>();
        settings['revision']++;
        return {
          'group_ids': sharing,
          'settings_revision': settings['revision'],
        };
      }
      settings = {...settings, ...body}..remove('expected_revision');
      settings['revision']++;
      return response;
    }
    if (path.endsWith('/reset')) {
      writes.add(copyJson(body!));
      savedLayouts[0]['revision']++;
      return {};
    }
    throw StateError('Unexpected synthetic request: $method $path');
  }
}

Future<PreferencesStore> mount(
  WidgetTester tester,
  SettingsApi api, {
  bool shell = false,
  GlobalKey<SettingsPageState>? key,
}) async {
  final store = PreferencesStore(api)..accept(api.response);
  addTearDown(store.dispose);
  addTearDown(api.dispose);
  await tester.pumpWidget(
    ListenableBuilder(
      listenable: store,
      builder: (_, _) => MaterialApp(
        theme: ThemeData(useMaterial3: true),
        darkTheme: ThemeData.dark(),
        themeMode: store.theme == 'dark' ? ThemeMode.dark : ThemeMode.light,
        home: shell
            ? DashboardShell(
                api: api,
                me: profile(api.role),
                preferences: store,
                refreshProfile: () async {},
                signOut: () async {},
                profileSaved: (_) {},
              )
            : Scaffold(
                body: SettingsPage(
                  key: key,
                  store: store,
                  me: profile(api.role),
                  profileSaved: (_) {},
                ),
              ),
      ),
    ),
  );
  await tester.pumpAndSettle();
  return store;
}

Future<void> click(WidgetTester tester, Finder finder) async {
  await tester.ensureVisible(finder);
  await tester.pumpAndSettle();
  await tester.tap(finder);
  await tester.pumpAndSettle();
}

Future<void> dark(WidgetTester tester) async {
  await click(tester, find.byKey(const ValueKey('Theme-light')));
  await click(tester, find.text('Dark B').last);
}

Future<void> navigate(WidgetTester tester, String name) async {
  await click(tester, find.byTooltip('Open navigation'));
  await click(tester, find.widgetWithText(ListTile, name));
}

void main() {
  for (final role in ['surfer', 'coach', 'admin']) {
    testWidgets(
      '$role sees only its navigation choices; Escape closes menu and restores focus',
      (tester) async {
        final api = SettingsApi(role);
        await mount(tester, api, shell: true);
        expect(find.byType(Drawer), findsNothing);
        await click(tester, find.byTooltip('Open navigation'));
        expect(find.widgetWithText(ListTile, 'History'), findsOneWidget);
        expect(
          find.widgetWithText(ListTile, 'Live'),
          role == 'surfer' ? findsNothing : findsOneWidget,
        );
        expect(
          find.widgetWithText(ListTile, 'Live Logs'),
          role == 'admin' ? findsOneWidget : findsNothing,
        );
        expect(
          find.widgetWithText(ListTile, 'Group Management'),
          role == 'coach' ? findsOneWidget : findsNothing,
        );
        for (var i = 0; i < 15; i++) {
          await tester.sendKeyEvent(LogicalKeyboardKey.tab);
          await tester.pump();
          expect(
            FocusManager.instance.primaryFocus!.ancestors.any(
              (node) => node.debugLabel == 'Navigation choices',
            ),
            true,
          );
        }
        await tester.sendKeyEvent(LogicalKeyboardKey.escape);
        await tester.pumpAndSettle();
        expect(
          FocusManager.instance.primaryFocus?.debugLabel,
          'Navigation menu',
        );
        expect(find.byTooltip('Close navigation'), findsNothing);
      },
    );
  }
  for (final width in [390.0, 834.0, 1440.0]) {
    testWidgets('settings fit at ${width.toInt()} px', (tester) async {
      tester.view.physicalSize = Size(width, 900);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await mount(tester, SettingsApi('admin'));
      await tester.drag(find.byType(ListView).first, const Offset(0, -1200));
      await tester.pumpAndSettle();
      expect(tester.takeException(), isNull);
    });
  }
  testWidgets('Cancel restores preview and makes no database write', (
    tester,
  ) async {
    final api = SettingsApi('coach');
    final store = await mount(tester, api);
    await dark(tester);
    expect(store.theme, 'dark');
    expect(api.settings['theme'], 'light');
    await click(tester, find.byKey(const ValueKey('Speed unit-kmh')));
    await click(tester, find.text('knt').last);
    expect(store.speedUnit, 'knt');
    await click(tester, find.text('Cancel changes'));
    expect(store.theme, 'light');
    expect(store.speedUnit, 'kmh');
    expect(api.writes, isEmpty);
  });
  testWidgets('X, menu toggle and backdrop close the overlay', (tester) async {
    await mount(tester, SettingsApi('coach'), shell: true);
    for (final tooltip in ['Close navigation', 'Toggle navigation']) {
      await click(tester, find.byTooltip('Open navigation'));
      await click(tester, find.byTooltip(tooltip));
      expect(find.byTooltip('Close navigation'), findsNothing);
    }
    await click(tester, find.byTooltip('Open navigation'));
    await tester.tapAt(const Offset(780, 300));
    await tester.pumpAndSettle();
    expect(find.byTooltip('Close navigation'), findsNothing);
  });
  testWidgets(
    'layout reset requires confirmation and sends its saved revision',
    (tester) async {
      final api = SettingsApi('coach')
        ..savedLayouts = [
          {
            'context': 'telemetry_history_single',
            'label': 'History · one surfer',
            'revision': 2,
          },
        ];
      await mount(tester, api);
      await click(tester, find.text('Reset'));
      await click(tester, find.widgetWithText(TextButton, 'Cancel'));
      expect(api.writes, isEmpty);
      await click(tester, find.text('Reset'));
      await click(tester, find.widgetWithText(FilledButton, 'Confirm'));
      expect(api.writes.single['expected_revision'], 2);
    },
  );
  testWidgets('failed save preserves the draft and does not report success', (
    tester,
  ) async {
    final api = SettingsApi('coach')..failSave = true;
    final store = await mount(tester, api);
    await dark(tester);
    await click(tester, find.text('Save display settings'));
    expect(store.theme, 'dark');
    expect(api.settings['theme'], 'light');
    expect(find.text('Display settings saved.'), findsNothing);
    expect(find.text('Synthetic network failure.'), findsOneWidget);
  });
  testWidgets('a conflicting draft can be reviewed and explicitly retried', (
    tester,
  ) async {
    final api = SettingsApi('coach');
    final store = await mount(tester, api);
    await dark(tester);
    api.settings['revision'] = 1;
    api.settings['speed_unit'] = 'mps';
    await click(tester, find.text('Save display settings'));
    expect(store.theme, 'dark');
    expect(find.text('Review and retry'), findsOneWidget);
    await click(tester, find.text('Review and retry'));
    expect(find.text('Review settings conflict'), findsOneWidget);
    await click(tester, find.text('Save my draft'));
    expect(api.writes.last['expected_revision'], 1);
    expect(api.settings['theme'], 'dark');
    expect(store.saved['revision'], 2);
  });
  testWidgets('Reload saved version discards the conflicting draft', (
    tester,
  ) async {
    final api = SettingsApi('coach');
    final store = await mount(tester, api);
    await dark(tester);
    api.settings['revision'] = 1;
    await click(tester, find.text('Save display settings'));
    await click(tester, find.text('Reload saved version'));
    expect(store.theme, 'light');
    expect(find.byKey(const ValueKey('Theme-light')), findsOneWidget);
  });
  testWidgets(
    'navigation asks before discarding and restores saved appearance',
    (tester) async {
      final api = SettingsApi('coach');
      final store = await mount(tester, api, shell: true);
      await navigate(tester, 'Settings');
      await dark(tester);
      await navigate(tester, 'History');
      expect(find.text('Discard unsaved changes?'), findsOneWidget);
      await click(tester, find.widgetWithText(TextButton, 'Cancel'));
      expect(store.theme, 'dark');
      await navigate(tester, 'History');
      await click(tester, find.widgetWithText(FilledButton, 'Confirm'));
      expect(store.theme, 'light');
      expect(find.text('Session history'), findsOneWidget);
    },
  );
  testWidgets(
    'sharing conflict never silently approves an older display draft',
    (tester) async {
      final api = SettingsApi('surfer');
      final store = await mount(tester, api);
      await dark(tester);
      await click(
        tester,
        find.widgetWithText(CheckboxListTile, 'Synthetic training'),
      );
      api.settings['speed_unit'] = 'mps';
      api.settings['revision'] = 1;
      await click(tester, find.text('Save sharing defaults'));
      await click(tester, find.text('Review and retry'));
      expect(find.text('Review sharing conflict'), findsOneWidget);
      await click(tester, find.widgetWithText(FilledButton, 'Confirm'));
      expect(api.sharing, ['synthetic-group']);
      expect(api.settings['speed_unit'], 'mps');
      expect(store.theme, 'dark');
      await click(tester, find.text('Save display settings'));
      expect(api.writes.last['expected_revision'], 0);
      expect(api.settings['speed_unit'], 'mps');
      expect(find.text('Review and retry'), findsOneWidget);
    },
  );
}
