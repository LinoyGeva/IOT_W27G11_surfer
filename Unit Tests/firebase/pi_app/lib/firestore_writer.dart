import 'dart:convert';

import 'package:http/http.dart' as http;

/// Public Firebase app settings, passed in with `--dart-define-from-file`.
class FirebaseConfig {
  const FirebaseConfig({required this.apiKey, required this.projectId});

  factory FirebaseConfig.fromEnvironment() => const FirebaseConfig(
    apiKey: String.fromEnvironment('FIREBASE_API_KEY'),
    projectId: String.fromEnvironment('FIREBASE_PROJECT_ID'),
  );

  final String apiKey;
  final String projectId;

  bool get isComplete => apiKey.isNotEmpty && projectId.isNotEmpty;
}

class FirebaseException implements Exception {
  FirebaseException(this.message);
  final String message;
  @override
  String toString() => message;
}

/// One stored test entry, as read back from Firestore.
class TestEntry {
  const TestEntry({
    required this.uuid,
    required this.timestamp,
    required this.source,
  });
  final String uuid;
  final DateTime timestamp;
  final String source;
}

/// Writes `test_entries/<uuid>` through the Firebase REST APIs.
///
/// Uses REST instead of the Firebase plugins because the Pi's emteria image
/// has no Google Play services. Signs in anonymously, so no admin key is
/// stored on the device; the Firestore rules decide what it may write.
class FirestoreWriter {
  FirestoreWriter(this.config, {http.Client? client})
    : _client = client ?? http.Client();

  static const collection = 'test_entries';
  static const _timeout = Duration(seconds: 15);

  final FirebaseConfig config;
  final http.Client _client;
  String? _idToken;

  Uri get _documentsUri => Uri.parse(
    'https://firestore.googleapis.com/v1/projects/${config.projectId}'
    '/databases/(default)/documents/$collection',
  );

  Map<String, String> get _authHeaders => {
    'Authorization': 'Bearer $_idToken',
    'Content-Type': 'application/json',
  };

  /// Creates a new anonymous Firebase user and keeps its ID token.
  Future<void> signInAnonymously() async {
    final uri = Uri.parse(
      'https://identitytoolkit.googleapis.com/v1/accounts:signUp'
      '?key=${config.apiKey}',
    );
    final response = await _client
        .post(
          uri,
          headers: {'Content-Type': 'application/json'},
          body: jsonEncode({'returnSecureToken': true}),
        )
        .timeout(_timeout);
    final body = _decode(response, 'Anonymous sign-in');
    final token = body['idToken'];
    if (token is! String || token.isEmpty) {
      throw FirebaseException('Anonymous sign-in returned no ID token');
    }
    _idToken = token;
  }

  /// Creates the entry; fails if a document with this UUID already exists.
  Future<void> createEntry(String uuid, DateTime timestamp) async {
    _requireSignIn();
    final uri = _documentsUri.replace(queryParameters: {'documentId': uuid});
    final response = await _client
        .post(
          uri,
          headers: _authHeaders,
          body: jsonEncode({
            'fields': {
              'uuid': {'stringValue': uuid},
              'timestamp': {
                'timestampValue': timestamp.toUtc().toIso8601String(),
              },
              'source': {'stringValue': 'synthetic'},
            },
          }),
        )
        .timeout(_timeout);
    _decode(response, 'Create entry');
  }

  Future<TestEntry> readEntry(String uuid) async {
    _requireSignIn();
    final response = await _client
        .get(Uri.parse('$_documentsUri/$uuid'), headers: _authHeaders)
        .timeout(_timeout);
    final body = _decode(response, 'Read entry');
    final fields = body['fields'];
    if (fields is! Map<String, dynamic>) {
      throw FirebaseException('Read entry returned no fields');
    }
    String field(String name, String type) {
      final value = (fields[name] as Map<String, dynamic>?)?[type];
      if (value is! String) {
        throw FirebaseException('Read entry is missing $name');
      }
      return value;
    }

    return TestEntry(
      uuid: field('uuid', 'stringValue'),
      timestamp: DateTime.parse(field('timestamp', 'timestampValue')),
      source: field('source', 'stringValue'),
    );
  }

  void close() => _client.close();

  void _requireSignIn() {
    if (_idToken == null) throw FirebaseException('Not signed in');
  }

  Map<String, dynamic> _decode(http.Response response, String step) {
    if (response.statusCode < 200 || response.statusCode >= 300) {
      throw FirebaseException(
        '$step failed: HTTP ${response.statusCode} ${_errorMessage(response)}',
      );
    }
    final decoded = jsonDecode(response.body);
    if (decoded is! Map<String, dynamic>) {
      throw FirebaseException('$step returned unexpected data');
    }
    return decoded;
  }

  static String _errorMessage(http.Response response) {
    try {
      final error = (jsonDecode(response.body) as Map)['error'];
      if (error is Map && error['message'] is String) return error['message'];
    } catch (_) {}
    return response.reasonPhrase ?? '';
  }
}

/// Signs in, creates one entry, reads it back and checks it.
/// Reports progress through [log]; returns the stored entry.
Future<TestEntry> runFirebaseCheck(
  FirestoreWriter writer, {
  required String uuid,
  required DateTime now,
  required void Function(String) log,
}) async {
  log('Signing in anonymously to ${writer.config.projectId}...');
  await writer.signInAnonymously();
  log('Creating ${FirestoreWriter.collection}/$uuid...');
  await writer.createEntry(uuid, now);
  log('Reading the entry back...');
  final entry = await writer.readEntry(uuid);
  if (entry.uuid != uuid) {
    throw FirebaseException('Stored uuid ${entry.uuid} does not match $uuid');
  }
  if (entry.timestamp.difference(now).inMilliseconds.abs() > 1) {
    throw FirebaseException(
      'Stored timestamp ${entry.timestamp} does not match ${now.toUtc()}',
    );
  }
  log('PASSED: $uuid at ${entry.timestamp.toUtc().toIso8601String()}');
  return entry;
}
