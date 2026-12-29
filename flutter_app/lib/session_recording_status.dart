import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';

String recordingStateLabel(Json session) {
  if (session['ended_at'] != null) return 'Ended';
  return switch (session['recording_state']) {
    'recording' => 'Recording',
    'paused' => 'Paused',
    _ => 'Status unknown',
  };
}

/// This is the controller's last confirmed state, independent of chart freezing/freshness.
class SessionRecordingStatus extends StatelessWidget {
  const SessionRecordingStatus({
    super.key,
    required this.session,
    required this.name,
    required this.timezone,
  });
  final Json session;
  final String name, timezone;
  @override
  Widget build(BuildContext context) {
    final state = recordingStateLabel(session);
    return Card(
      child: ListTile(
        leading: Icon(switch (state) {
          'Paused' => Icons.pause_circle_outline,
          'Recording' => Icons.fiber_manual_record,
          'Ended' => Icons.check_circle_outline,
          _ => Icons.help_outline,
        }),
        title: Text('$name · $state'),
        subtitle: Text(
          [
            switch (state) {
              'Paused' =>
                'Capture is paused. Last recorded data stays visible.',
              'Recording' => 'Controller reported recording. Upload availability is shown separately.',
              'Ended' => 'Capture has ended.',
              _ =>
                'This controller has not reported whether capture is paused.',
            },
            if (session['recording_state_uploaded_at'] case final String at)
              'Last confirmed: ${formatTime(at, timezone)}. Offline changes arrive after reconnection.',
          ].join('\n'),
        ),
      ),
    );
  }
}
