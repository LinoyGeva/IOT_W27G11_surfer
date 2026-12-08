// Synthetic responses only: no network or Firebase project is used.
import 'dart:convert';

import 'package:firebase_pi_test/firestore_writer.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

const config = FirebaseConfig(apiKey: 'test-key', projectId: 'demo-project');
const uuid = '0b6f0f6e-8d2a-4c5e-9f3a-1e2d3c4b5a69';
final now = DateTime.utc(2026, 12, 8, 12, 30, 15, 123, 456);

/// Fake Firebase that stores created documents in memory.
class FakeFirebase {
  final requests = <http.Request>[];
  final documents = <String, Map<String, dynamic>>{};
  int signUpStatus = 200;
  String? storedUuidOverride;

  late final client = MockClient((request) async {
    requests.add(request);
    final path = request.url.path;
    if (path.endsWith('accounts:signUp')) {
      return signUpStatus == 200
          ? _json({'idToken': 'token-123'})
          : _json({
              'error': {'message': 'ADMIN_ONLY_OPERATION'},
            }, status: signUpStatus);
    }
    if (request.headers['Authorization'] != 'Bearer token-123') {
      return _json({
        'error': {'message': 'Missing or insufficient permissions.'},
      }, status: 403);
    }
    if (request.method == 'POST' && path.endsWith('/test_entries')) {
      final id = request.url.queryParameters['documentId']!;
      final fields = Map<String, dynamic>.from(
        jsonDecode(request.body)['fields'],
      );
      if (storedUuidOverride != null) {
        fields['uuid'] = {'stringValue': storedUuidOverride};
      }
      documents[id] = fields;
      return _json({'name': '$path/$id', 'fields': fields});
    }
    if (request.method == 'GET') {
      final fields = documents[path.split('/').last];
      return fields == null
          ? _json({
              'error': {'message': 'Not found'},
            }, status: 404)
          : _json({'fields': fields});
    }
    return _json({}, status: 400);
  });

  static http.Response _json(Object body, {int status = 200}) =>
      http.Response(jsonEncode(body), status);
}

void main() {
  test('signs in anonymously with the API key', () async {
    final fake = FakeFirebase();
    await FirestoreWriter(config, client: fake.client).signInAnonymously();

    final request = fake.requests.single;
    expect(request.url.host, 'identitytoolkit.googleapis.com');
    expect(request.url.queryParameters['key'], 'test-key');
    expect(jsonDecode(request.body), {'returnSecureToken': true});
  });

  test(
    'creates test_entries/<uuid> with uuid, UTC timestamp and source',
    () async {
      final fake = FakeFirebase();
      final writer = FirestoreWriter(config, client: fake.client);
      await writer.signInAnonymously();
      await writer.createEntry(uuid, now);

      final request = fake.requests.last;
      expect(
        request.url.path,
        '/v1/projects/demo-project/databases/(default)/documents/test_entries',
      );
      expect(request.url.queryParameters['documentId'], uuid);
      expect(jsonDecode(request.body)['fields'], {
        'uuid': {'stringValue': uuid},
        'timestamp': {'timestampValue': '2026-12-08T12:30:15.123456Z'},
        'source': {'stringValue': 'synthetic'},
      });
    },
  );

  test('check passes when the entry reads back unchanged', () async {
    final fake = FakeFirebase();
    final lines = <String>[];
    final entry = await runFirebaseCheck(
      FirestoreWriter(config, client: fake.client),
      uuid: uuid,
      now: now,
      log: lines.add,
    );

    expect(entry.uuid, uuid);
    expect(entry.timestamp, now);
    expect(entry.source, 'synthetic');
    expect(lines.last, startsWith('PASSED: $uuid'));
  });

  test('check fails when the stored uuid differs', () async {
    final fake = FakeFirebase()..storedUuidOverride = 'other';
    expect(
      runFirebaseCheck(
        FirestoreWriter(config, client: fake.client),
        uuid: uuid,
        now: now,
        log: (_) {},
      ),
      throwsA(isA<FirebaseException>()),
    );
  });

  test('reports the Firebase error when sign-in is rejected', () async {
    final fake = FakeFirebase()..signUpStatus = 400;
    expect(
      FirestoreWriter(config, client: fake.client).signInAnonymously(),
      throwsA(
        isA<FirebaseException>().having(
          (e) => e.message,
          'message',
          contains('HTTP 400 ADMIN_ONLY_OPERATION'),
        ),
      ),
    );
  });

  test('refuses to write before signing in', () {
    final writer = FirestoreWriter(config, client: FakeFirebase().client);
    expect(writer.createEntry(uuid, now), throwsA(isA<FirebaseException>()));
  });

  test('config is incomplete without API key or project', () {
    expect(const FirebaseConfig(apiKey: '', projectId: 'p').isComplete, false);
    expect(config.isComplete, true);
  });
}
