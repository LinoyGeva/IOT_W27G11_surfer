// Synthetic timestamp provenance; no Firebase or device connections.
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/session_browser.dart';
import 'package:aerovision_dashboard/telemetry_widgets.dart';

import 'telemetry_fixture.dart';

void main() {
  test(
    'time provenance distinguishes unverified, calibrated and legacy sessions',
    () {
      expect(
        sessionTimeNotice({'time_quality': 'device_unverified'}),
        contains('Time unverified'),
      );
      expect(
        sessionTimeNotice({'time_quality': 'unknown'}),
        contains('unavailable'),
      );
      expect(sessionTimeNotice({'time_quality': 'network_calibrated'}), isNull);
      expect(sessionTimeNotice({}), isNull);
    },
  );

  testWidgets(
    'unverified status does not present an exact sample age as trustworthy',
    (tester) async {
      final api = LiveApi();
      final prefs = preferences(api);
      addTearDown(api.dispose);
      addTearDown(prefs.dispose);
      Widget screen(String quality) {
        final item = {
          'metadata': metadata('offline')
            ..['session']['time_quality'] = quality,
          'latest': latest(7, at.subtract(const Duration(days: 5))),
        };
        return MaterialApp(
          home: Scaffold(
            body: Builder(
              builder: (context) {
                return TelemetryWidgets(
                  context: context,
                  preferences: prefs,
                  snapshot: {'stream_policy': policy},
                  cursor: at,
                  charts: {},
                  chartErrors: {},
                  colors: {},
                  bound: (_) => [item],
                  chartKey: (_, _, _) => 'unused',
                  retry: () async {},
                ).render(context, <String, dynamic>{
                  'type': 'data_status',
                  'settings': {'title': 'Data status', 'source': 'focus'},
                });
              },
            ),
          ),
        );
      }

      await tester.pumpWidget(screen('device_unverified'));
      expect(
        find.text('Time unverified · timestamps use the Pi clock'),
        findsOneWidget,
      );
      expect(find.textContaining(' s old'), findsNothing);
      expect(find.textContaining('time unverified'), findsNWidgets(3));
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(screen('network_calibrated'));
      expect(find.textContaining(' s old'), findsNWidgets(3));
      expect(find.textContaining('Time unverified'), findsNothing);
    },
  );
}
