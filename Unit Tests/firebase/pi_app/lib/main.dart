import 'package:material_ui/material_ui.dart';
import 'package:uuid/uuid.dart';

import 'firestore_writer.dart';

/// Runs the check and reports each status line through the callback.
typedef FirebaseCheck = Future<void> Function(void Function(String) log);

Future<void> liveFirebaseCheck(void Function(String) log) async {
  final config = FirebaseConfig.fromEnvironment();
  if (!config.isComplete) {
    throw FirebaseException(
      'Missing FIREBASE_API_KEY or FIREBASE_PROJECT_ID; '
      'run with --dart-define-from-file (see README)',
    );
  }
  final writer = FirestoreWriter(config);
  try {
    await runFirebaseCheck(
      writer,
      uuid: const Uuid().v4(),
      now: DateTime.now(),
      log: log,
    );
  } finally {
    writer.close();
  }
}

void main() {
  runApp(const FirebaseTestApp(check: liveFirebaseCheck));
}

class FirebaseTestApp extends StatefulWidget {
  const FirebaseTestApp({super.key, required this.check});

  final FirebaseCheck check;

  @override
  State<FirebaseTestApp> createState() => _FirebaseTestAppState();
}

class _FirebaseTestAppState extends State<FirebaseTestApp> {
  final List<String> _lines = [];
  bool _running = false;

  @override
  void initState() {
    super.initState();
    _run();
  }

  void _log(String line) {
    debugPrint('[FIREBASE] $line');
    if (mounted) setState(() => _lines.add(line));
  }

  Future<void> _run() async {
    setState(() {
      _running = true;
      _lines.clear();
    });
    try {
      await widget.check(_log);
    } catch (error) {
      _log('FAILED: $error');
    }
    if (mounted) setState(() => _running = false);
  }

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      home: Scaffold(
        appBar: AppBar(title: const Text('Firebase test')),
        body: ListView(
          padding: const EdgeInsets.all(16),
          children: [for (final line in _lines) Text(line)],
        ),
        floatingActionButton: FloatingActionButton.extended(
          onPressed: _running ? null : _run,
          label: Text(_running ? 'Running...' : 'Run again'),
        ),
      ),
    );
  }
}
