// Synthetic UI fixtures; backend tests enforce the role boundary.
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/admin_session_groups.dart';
import 'package:aerovision_dashboard/api.dart';

import 'sessions_test.dart' as fixture;

void main() {
  test('admin browser loads the global group directory without membership filtering', () async {
    final api = fixture.SessionsApi(role: 'admin');
    final state = fixture.browser(api);
    await state.refresh();
    expect(api.requests, contains('/session-groups'));
    expect(api.requests, isNot(contains('/groups')));
    expect(state.groups.length, 2);
    expect(state.sessions.length, 6);
    state.toggle(state.sessions.first);
    await state.refresh(background: true);
    expect(state.selected.length, 1);
  });
  testWidgets(
    'admin sessions render alphabetic groups then surfers and keep ungrouped surfers visible',
    (tester) async {
      tester.view.physicalSize = const Size(900, 1400);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final groups = <Json>[
        {'group_id': 'z', 'group_name': 'Zulu team'},
        {'group_id': 'a', 'group_name': 'Alpha team'},
      ];
      final people = <Json>[
        {
          'user': {'user_id': 'zoe', 'display_name': 'Zoe'},
          'matching_groups': [groups[1]],
        },
        {
          'user': {'user_id': 'amy', 'display_name': 'Amy'},
          'matching_groups': [groups[1], groups[0]],
        },
        {
          'user': {'user_id': 'solo', 'display_name': 'Solo'},
          'matching_groups': [],
        },
      ];
      final sessions = <Json>[
        {
          'owner': {'user_id': 'amy'},
          'session': {'session_id': 's1'},
        },
        {
          'owner': {'user_id': 'solo'},
          'session': {'session_id': 's2'},
        },
      ];
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SingleChildScrollView(
              child: AdminSessionGroups(
                groups: groups,
                surfers: people,
                sessions: sessions,
                sessionCard: (view) =>
                    Text('Saved ${view['session']['session_id']}'),
              ),
            ),
          ),
        ),
      );
      expect(
        tester.getTopLeft(find.text('Alpha team')).dy,
        lessThan(tester.getTopLeft(find.text('Zulu team')).dy),
      );
      expect(find.text('Ungrouped'), findsOneWidget);
      await tester.tap(find.text('Alpha team'));
      await tester.pumpAndSettle();
      expect(
        tester.getTopLeft(find.text('Amy').first).dy,
        lessThan(tester.getTopLeft(find.text('Zoe')).dy),
      );
      await tester.tap(find.text('Amy').first);
      await tester.pumpAndSettle();
      expect(find.text('Saved s1'), findsOneWidget);
      await tester.tap(find.text('Ungrouped'));
      await tester.pumpAndSettle();
      expect(find.text('Solo'), findsOneWidget);
      expect(find.text('Saved s2'), findsOneWidget);
      expect(tester.takeException(), isNull);
    },
  );
  testWidgets(
    'admin session page uses global labels and preserves the selection action',
    (tester) async {
      final api = fixture.SessionsApi(role: 'admin');
      api.groupBadges = [api.groupBadges.first];
      api.views = [fixture.view(1, role: 'admin')];
      await fixture.mount(tester, api);
      expect(find.text('All groups'), findsOneWidget);
      expect(find.text('All surfers'), findsOneWidget);
      expect(api.requests, contains('/session-groups'));
      await tester.ensureVisible(find.text('Synthetic surfer 1').last);
      await tester.tap(find.text('Synthetic surfer 1').last);
      await tester.pumpAndSettle();
      final card = find.widgetWithText(CheckboxListTile, 'Synthetic session 1');
      await tester.ensureVisible(card);
      await tester.tap(card);
      await tester.pumpAndSettle();
      expect(tester.widget<CheckboxListTile>(card).value, isTrue);
      await tester.drag(find.byType(ListView), const Offset(0, 1600));
      await tester.pumpAndSettle();
      expect(find.text('Selected 1/4'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );
}
