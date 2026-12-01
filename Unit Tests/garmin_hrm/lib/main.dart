import 'package:material_ui/material_ui.dart';

import 'ble_connection.dart';
import 'heart_rate.dart';

/// A test run that reports its progress through [onStatus].
typedef HeartRateTest = Future<void> Function(StatusCallback onStatus);

void main() => runApp(const MyApp());

/// Connects to the band, then reports each heart-rate reading and disconnect.
Future<void> runHeartRateTest(StatusCallback onStatus) async {
  final device = await connectToDevice(
    service: heartRateService,
    onStatus: onStatus,
  );
  final label = deviceLabel(device);
  disconnections(device.connectionState)
      .listen((_) => onStatus('Disconnected from $label.'));

  onStatus('Waiting for heart-rate data from $label...');
  await listenToHeartRate(
    device,
    onReading: (reading) => onStatus('$reading'),
    onError: (error) => onStatus('Invalid packet: $error'),
  );
}

class MyApp extends StatelessWidget {
  const MyApp({super.key, this.test = runHeartRateTest});

  final HeartRateTest test;

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      title: 'Garmin HRM test',
      home: StatusPage(test: test),
    );
  }
}

/// Runs [test] once and shows its latest status line.
class StatusPage extends StatefulWidget {
  const StatusPage({super.key, required this.test});

  final HeartRateTest test;

  @override
  State<StatusPage> createState() => _StatusPageState();
}

class _StatusPageState extends State<StatusPage> {
  String _status = 'Starting...';

  @override
  void initState() {
    super.initState();
    widget.test(_setStatus).catchError((Object error) {
      _setStatus('Failed: $error');
    });
  }

  void _setStatus(String status) {
    debugPrint('[HRM] $status');
    if (mounted) setState(() => _status = status);
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Garmin HRM test')),
      body: Center(
        child: Padding(
          padding: const EdgeInsets.all(24),
          child: Text(_status, textAlign: TextAlign.center),
        ),
      ),
    );
  }
}
