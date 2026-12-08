import 'package:firebase_pi_test/main.dart';
import 'package:flutter_test/flutter_test.dart';

void main() {
  testWidgets('shows each status line of the check', (tester) async {
    await tester.pumpWidget(
      FirebaseTestApp(
        check: (log) async {
          log('Signing in anonymously to demo-project...');
          log('PASSED: abc');
        },
      ),
    );
    await tester.pumpAndSettle();

    expect(
      find.text('Signing in anonymously to demo-project...'),
      findsOneWidget,
    );
    expect(find.text('PASSED: abc'), findsOneWidget);
    expect(find.text('Run again'), findsOneWidget);
  });

  testWidgets('shows failures', (tester) async {
    await tester.pumpWidget(
      FirebaseTestApp(check: (log) async => throw Exception('no network')),
    );
    await tester.pumpAndSettle();

    expect(find.text('FAILED: Exception: no network'), findsOneWidget);
  });
}
