// Synthetic UI/selection evidence only; emulator tests enforce server privacy.
import 'dart:async';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/preferences.dart';
import 'package:aerovision_dashboard/session_browser.dart';
import 'package:aerovision_dashboard/sessions.dart';

class FakeAuth extends Fake implements FirebaseAuth {}

Json view(int n, {String role = 'coach', bool open = false, int? owner}) => {
  'session': {
    'session_id': 'session-$n',
    'user_id': 'surfer-${owner ?? n}',
    'display_name': 'Synthetic session $n',
    'started_at': '2026-12-11T08:00:00Z',
    'ended_at': open ? null : '2026-12-11T09:00:00Z',
    'last_received_at': null,
    'sharing_revision': 0,
  },
  'owner': {
    'user_id': 'surfer-${owner ?? n}',
    'display_name': 'Synthetic surfer ${owner ?? n}',
    'user_type': 'surfer',
  },
  'matching_groups': [
    {'group_id': 'north', 'group_name': 'Synthetic north'},
    {'group_id': 'south', 'group_name': 'Synthetic south'},
  ],
  'capabilities': {
    'can_rename': role == 'surfer',
    'can_view_live': open && role != 'surfer',
    'can_view_history': !open,
  },
  'upload_health': 'never',
};

class SessionsApi extends DashboardApi {
  SessionsApi({this.role = 'coach', this.open = false}) : super(FakeAuth());
  final String role;
  final bool open;
  final requests = <String>[];
  final writes = <Json>[];
  final denied = <String>{};
  bool failSave = false, failReads = false;
  List<Json> groupBadges = [
    {'group_id': 'north', 'group_name': 'Synthetic north'},
    {'group_id': 'south', 'group_name': 'Synthetic south'},
  ];
  late List<Json> views = [
    for (var i = 1; i <= 5; i++) view(i, role: role, open: open),
    view(6, owner: 1, role: role, open: open),
  ];
  Completer<Json>? pendingPage;
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    requests.add(path);
    final uri = Uri.parse(path);
    if (method == 'GET') {
      if (failReads) throw const ApiException('Synthetic network failure.');
      if (uri.path == '/session-groups') {
        return {'items': groupBadges, 'next_cursor': null};
      }
      if (uri.path == '/groups') {
        return {
          'items': [
            for (final g in groupBadges)
              {
                'group': g,
                'membership': {'membership_status': 'approved'},
              },
          ],
          'next_cursor': null,
        };
      }
      if (uri.path == '/surfers') {
        return {
          'items': [
            for (var i = 1; i <= 5; i++)
              {
                'user': {
                  'user_id': 'surfer-$i',
                  'display_name': 'Synthetic surfer $i',
                },
                'matching_groups': groupBadges,
              },
          ],
          'next_cursor': null,
        };
      }
      if (uri.path == '/sessions') {
        if (pendingPage != null) {
          final page = pendingPage!;
          pendingPage = null;
          return page.future;
        }
        return {
          'items': views.where((v) => !denied.contains(sessionId(v))).toList(),
          'next_cursor': null,
        };
      }
      if (uri.path.startsWith('/sessions/')) {
        final id = uri.pathSegments.last;
        if (denied.contains(id)) {
          throw const ApiException('Unavailable.', status: 404);
        }
        return views.firstWhere((v) => sessionId(v) == id);
      }
    }
    if (method == 'PATCH') {
      writes.add(body!);
      if (failSave) throw const ApiException('Synthetic save failure.');
      views.firstWhere(
        (v) => sessionId(v) == uri.pathSegments.last,
      )['session']['display_name'] = body['display_name'];
      return {};
    }
    throw StateError('Unexpected request: $method $path');
  }
}

Future<void> click(WidgetTester tester, Finder finder) async {
  await tester.ensureVisible(finder);
  await tester.pumpAndSettle();
  await tester.tap(finder);
  await tester.pumpAndSettle();
}

Future<void> mount(
  WidgetTester tester,
  SessionsApi api, {
  String? direct,
}) async {
  final preferences = PreferencesStore(api)
    ..accept({
      'settings': {'timezone': 'Asia/Jerusalem'},
    });
  addTearDown(preferences.dispose);
  addTearDown(api.dispose);
  await tester.pumpWidget(
    MaterialApp(
      home: Scaffold(
        body: SessionsPage(
          api: api,
          role: api.role,
          mode: api.open ? 'live' : 'history',
          preferences: preferences,
          initialSession: direct,
        ),
      ),
    ),
  );
  await tester.pumpAndSettle();
}

SessionBrowser browser(SessionsApi api) {
  final result = SessionBrowser(
    api,
    role: api.role,
    mode: api.open ? 'live' : 'history',
  );
  addTearDown(result.dispose);
  addTearDown(api.dispose);
  return result;
}

void main() {
  test(
    'selection is keyed by session ID, limited to four distinct surfers',
    () async {
      final api = SessionsApi();
      final state = browser(api);
      await state.refresh();
      state.toggle(state.sessions[0]);
      state.toggle(state.sessions.last);
      expect(state.selected.length, 1);
      expect(state.notice, contains('one session per surfer'));
      for (var i = 1; i < 5; i++) {
        state.toggle(state.sessions[i]);
      }
      expect(state.selected.length, 4);
      expect(state.notice, contains('four surfers'));
      state.groupId = 'south';
      await state.refresh();
      expect(state.selected.length, 4);
      expect(api.requests.any((p) => p.contains('group_id=south')), true);
      state.toggle(state.sessions[0]);
      expect(state.selected.length, 3);
    },
  );
  test('reconciliation retains another group grant and clears revoked selections/details', () async {
    final api = SessionsApi();
    final state = browser(api);
    await state.refresh();
    state.toggle(state.sessions[0]);
    await state.inspect(state.sessions[0]);
    state.groupId = 'north';
    api.groupBadges.removeAt(0);
    api.views[0]['matching_groups'] = [api.groupBadges[0]];
    await state.refresh();
    expect(state.groupId, isNull);
    expect(state.selected.length, 1);
    expect(state.detail!['matching_groups'], hasLength(1));
    api.denied.add('session-1');
    await state.refresh();
    expect(state.selected, isEmpty);
    expect(state.detail, isNull);
    expect(state.notice, contains('no longer available'));
  });
  test('stale list responses cannot replace a newer filter result', () async {
    final api = SessionsApi();
    final state = browser(api);
    final delayed = Completer<Json>();
    api.pendingPage = delayed;
    final old = state.refresh();
    await Future<void>.delayed(Duration.zero);
    state.groupId = 'south';
    await state.refresh();
    delayed.complete({'items': [], 'next_cursor': null});
    await old;
    expect(state.sessions, hasLength(6));
    expect(state.groupId, 'south');
  });
  test('read failures discard private details and selections', () async {
    final api = SessionsApi();
    final state = browser(api);
    await state.refresh();
    state.toggle(state.sessions[0]);
    await state.inspect(state.sessions[0]);
    api.failReads = true;
    await state.refresh();
    expect(state.selected, isEmpty);
    expect(state.detail, isNull);
    expect(state.sessions, isEmpty);
    expect(state.error, contains('network failure'));
  });
  test(
    'pagination preserves existing filters and follows empty pages',
    () async {
      final api = SessionsApi();
      api.pendingPage = Completer<Json>()
        ..complete({'items': [], 'next_cursor': 'opaque-cursor'});
      final state = browser(api)..groupId = 'south';
      await state.refresh();
      expect(state.cursor, 'opaque-cursor');
      await state.more();
      expect(state.sessions, hasLength(6));
      expect(
        api.requests.last,
        contains('group_id=south&cursor=opaque-cursor'),
      );
      api.pendingPage = Completer<Json>()
        ..complete({
          'items': [api.views.first],
          'next_cursor': 'background-cursor',
        });
      await state.refresh(background: true);
      expect(api.requests.last, contains('cursor=background-cursor'));
      expect(state.sessions, hasLength(6));
    },
  );
  for (final width in [390.0, 834.0, 1440.0]) {
    testWidgets('session browsing fits at ${width.toInt()} px', (tester) async {
      tester.view.physicalSize = Size(width, 1000);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      await mount(tester, SessionsApi(open: true));
      expect(find.text('Live sessions'), findsOneWidget);
      await click(tester, find.text('Details').first);
      expect(find.text('Session details'), findsOneWidget);
      expect(find.text('Rename session'), findsNothing);
      expect(tester.takeException(), isNull);
    });
  }
  testWidgets('surfer sees own/shared tabs and can clear an owned name', (
    tester,
  ) async {
    final api = SessionsApi(role: 'surfer');
    await mount(tester, api, direct: 'session-1');
    expect(find.text('My sessions'), findsOneWidget);
    expect(find.text('Shared with me'), findsOneWidget);
    await click(tester, find.text('Rename session'));
    await tester.enterText(find.byType(TextField), '');
    await click(tester, find.widgetWithText(FilledButton, 'Save'));
    expect(api.writes.single, {'display_name': null});
    await tester.drag(find.byType(ListView).first, const Offset(0, 1500));
    await tester.pumpAndSettle();
    await click(tester, find.text('Shared with me'));
    expect(api.requests.any((p) => p.contains('scope=shared')), true);
  });
  testWidgets('failed rename keeps the dialog draft for retry', (tester) async {
    final api = SessionsApi(role: 'surfer')..failSave = true;
    await mount(tester, api, direct: 'session-1');
    await click(tester, find.text('Rename session'));
    await tester.enterText(find.byType(TextField), 'Synthetic updated session');
    await click(tester, find.widgetWithText(FilledButton, 'Save'));
    expect(find.text('Synthetic save failure.'), findsOneWidget);
    expect(
      find.widgetWithText(TextField, 'Synthetic updated session'),
      findsOneWidget,
    );
  });
  testWidgets('an inaccessible direct link shows no private details', (
    tester,
  ) async {
    final api = SessionsApi()..denied.add('session-1');
    await mount(tester, api, direct: 'session-1');
    expect(find.text('This session is unavailable.'), findsOneWidget);
    expect(find.text('Session details'), findsNothing);
    expect(find.text('Synthetic session 1'), findsNothing);
  });
  testWidgets('offline session time warning appears in list and details', (
    tester,
  ) async {
    final api = SessionsApi();
    api.views.first['session']['time_quality'] = 'device_unverified';
    await mount(tester, api);
    expect(
      find.text('Time unverified · timestamps use the Pi clock'),
      findsOneWidget,
    );
    await click(tester, find.text('Details').first);
    expect(
      find.text('Time unverified · timestamps use the Pi clock'),
      findsWidgets,
    );
    expect(tester.takeException(), isNull);
  });
}
