// Synthetic API/metadata only. No real controller, accounts or cloud writes.
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/session_recording_status.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'live_test.dart' show mount;
import 'telemetry_fixture.dart';

class StatusApi extends LiveApi {
  String state = 'recording';
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    final reply = await super.request(method, path, body);
    if (Uri.parse(path).path == '/live/snapshot') {
      for (final item in reply['items'] as List) {
        item['metadata']['session']['recording_state'] = state;
        item['metadata']['session']['recording_state_uploaded_at'] = time
            .toIso8601String();
      }
    }
    return reply;
  }
}

void main() {
  test(
    'old open sessions have unknown status and ended always takes precedence',
    () {
      expect(recordingStateLabel({'ended_at': null}), 'Status unknown');
      expect(
        recordingStateLabel({
          'ended_at': '2026-12-13T08:00:00Z',
          'recording_state': 'paused',
        }),
        'Ended',
      );
    },
  );
  testWidgets(
    'paused session explains capture stopped while data stays visible',
    (tester) async {
      await tester.pumpWidget(
        const MaterialApp(
          home: Scaffold(
            body: SessionRecordingStatus(
              session: {'ended_at': null, 'recording_state': 'paused'},
              name: 'Synthetic surfer',
              timezone: 'UTC',
            ),
          ),
        ),
      );
      expect(find.text('Synthetic surfer · Paused'), findsOneWidget);
      expect(find.textContaining('Capture is paused.'), findsOneWidget);
    },
  );
  testWidgets(
    'controller state remains current while coach freezes chart values',
    (tester) async {
      final api = StatusApi();
      await mount(tester, api);
      await tester.pumpAndSettle();
      expect(find.text('Synthetic one · Recording'), findsOneWidget);
      await tester.tap(find.text('Freeze view'));
      await tester.pumpAndSettle();
      api.state = 'paused';
      api.feeds.last.controller.add('sync_required');
      await tester.pumpAndSettle();
      expect(find.text('Synthetic one · Paused'), findsOneWidget);
      expect(find.text('Back to live'), findsOneWidget);
      await tester.pumpWidget(const SizedBox());
    },
  );
}
