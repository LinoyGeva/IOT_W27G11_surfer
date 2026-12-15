// Synthetic UI fixtures; authorization is tested against Firebase Emulators.
import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/accounts.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/groups.dart';

class FakeAuth extends Fake implements FirebaseAuth {}

class FakeApi extends DashboardApi {
  FakeApi() : super(FakeAuth());
  Json? submitted;
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    if (path == '/groups/join-preview') {
      return {
        'group_id': 'synthetic-group',
        'group_name': 'Synthetic group',
        'head_coach_name': 'Synthetic Head Coach',
      };
    }
    submitted = body;
    return {'membership_status': 'pending'};
  }
}

void main() {
  for (final width in [390.0, 834.0, 1440.0]) {
    testWidgets(
      'account form fits at ${width.toInt()} px and offers no admin registration',
      (tester) async {
        tester.view.physicalSize = Size(width, 900);
        tester.view.devicePixelRatio = 1;
        addTearDown(tester.view.resetPhysicalSize);
        addTearDown(tester.view.resetDevicePixelRatio);
        await tester.pumpWidget(
          MaterialApp(
            home: AuthPage(
              auth: FakeAuth(),
              authenticate: (_, _, _, _, _) async {},
            ),
          ),
        );
        await tester.tap(find.text('Create an account'));
        await tester.pumpAndSettle();
        await tester.tap(find.byType(DropdownButtonFormField<String>));
        await tester.pumpAndSettle();
        expect(find.text('Coach'), findsWidgets);
        expect(find.text('Surfer'), findsWidgets);
        expect(find.text('Admin'), findsNothing);
        expect(tester.takeException(), isNull);
      },
    );
  }

  testWidgets(
    'empty registration stays local and displays validation feedback',
    (tester) async {
      var calls = 0;
      await tester.pumpWidget(
        MaterialApp(
          home: AuthPage(
            auth: FakeAuth(),
            authenticate: (_, _, _, _, _) async {
              calls++;
            },
          ),
        ),
      );
      await tester.tap(find.text('Create an account'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.widgetWithText(FilledButton, 'Sign up'));
      await tester.tap(find.widgetWithText(FilledButton, 'Sign up'));
      await tester.pumpAndSettle();
      expect(calls, 0);
      expect(find.text('Enter a display name.'), findsOneWidget);
      expect(find.text('Enter your email address.'), findsOneWidget);
    },
  );

  for (final verified in [false, true]) {
    testWidgets(
      'joining requires policy consent and verified email ($verified)',
      (tester) async {
        final api = FakeApi();
        addTearDown(api.dispose);
        await tester.pumpWidget(
          MaterialApp(
            home: Builder(
              builder: (context) => Scaffold(
                body: TextButton(
                  onPressed: () => showDialog<void>(
                    context: context,
                    builder: (_) => JoinDialog(
                      api: api,
                      initial: 'synthetic-invitation',
                      verified: verified,
                    ),
                  ),
                  child: const Text('Open invitation'),
                ),
              ),
            ),
          ),
        );
        await tester.tap(find.text('Open invitation'));
        await tester.pumpAndSettle();
        await tester.tap(find.text('Preview group'));
        await tester.pumpAndSettle();
        expect(
          find.textContaining('existing and future sessions'),
          findsOneWidget,
        );
        expect(
          tester
              .widget<FilledButton>(
                find.widgetWithText(FilledButton, 'Request membership'),
              )
              .onPressed,
          isNull,
        );
        await tester.tap(find.byType(CheckboxListTile));
        await tester.pumpAndSettle();
        final submit = tester.widget<FilledButton>(
          find.widgetWithText(FilledButton, 'Request membership'),
        );
        if (verified) {
          expect(submit.onPressed, isNotNull);
          await tester.tap(find.text('Request membership'));
          await tester.pumpAndSettle();
          expect(api.submitted?['consent'], true);
        } else {
          expect(submit.onPressed, isNull);
          expect(api.submitted, isNull);
        }
      },
    );
  }
}
