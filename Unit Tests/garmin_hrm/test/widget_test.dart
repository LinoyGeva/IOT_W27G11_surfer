// Widget checks use a synthetic test run; no Bluetooth hardware is involved.

import 'package:flutter_test/flutter_test.dart';

import 'package:garmin_hrm_test/main.dart';

void main() {
  testWidgets('shows status reported by the test run', (tester) async {
    await tester.pumpWidget(
      MyApp(test: (onStatus) async => onStatus('72 BPM | contact: yes')),
    );
    await tester.pump();

    expect(find.text('72 BPM | contact: yes'), findsOneWidget);
  });

  testWidgets('shows failures', (tester) async {
    await tester.pumpWidget(
      MyApp(test: (_) async => throw StateError('no band')),
    );
    await tester.pump();

    expect(find.textContaining('Failed'), findsOneWidget);
  });
}
