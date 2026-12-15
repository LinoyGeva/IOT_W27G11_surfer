// Synthetic transport only; no Firebase credentials or external requests.
import 'dart:async';
import 'dart:convert';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:aerovision_dashboard/api.dart';

class SyntheticUser extends Fake implements User {
  @override
  String get uid => 'synthetic-user';
  @override
  Future<String?> getIdToken([bool forceRefresh = false]) async =>
      'synthetic-id-token';
}

class SyntheticAuth extends Fake implements FirebaseAuth {
  @override
  User? currentUser = SyntheticUser();
}

class EventClient extends http.BaseClient {
  final bodies = [StreamController<List<int>>()];
  StreamController<List<int>> get body => bodies.last;
  final requests = <http.BaseRequest>[];
  bool closed = false;
  bool aborted = false;
  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) async {
    if (requests.isNotEmpty) bodies.add(StreamController<List<int>>());
    requests.add(request);
    if (request is http.AbortableRequest) {
      unawaited(
        request.abortTrigger!.then((_) {
          aborted = true;
        }),
      );
    }
    return http.StreamedResponse(
      body.stream,
      200,
      headers: {'content-type': 'text/event-stream'},
    );
  }

  @override
  void close() {
    closed = true;
    for (final stream in bodies) {
      unawaited(stream.close());
    }
  }
}

void main() {
  test(
    'SSE uses header auth, parses fragmented events and cancels on close',
    () async {
      final client = EventClient();
      final api = DashboardApi(SyntheticAuth(), eventClient: () => client);
      final feed = api.subscribe('/live/events?session_ids=synthetic-session');
      final received = <String>[];
      final subscription = feed.events.listen(received.add);
      await Future<void>.delayed(Duration.zero);
      expect(
        client.requests.single.headers['Authorization'],
        'Bearer synthetic-id-token',
      );
      expect(
        client.requests.single.url.queryParameters.containsKey('token'),
        false,
      );
      client.body.add(utf8.encode('event: sync_'));
      client.body.add(
        utf8.encode('required\ndata: {}\n\nevent: session_ended\ndata: {}\n\n'),
      );
      await Future<void>.delayed(Duration.zero);
      expect(received, ['sync_required', 'session_ended']);
      feed.close();
      await subscription.cancel();
      api.dispose();
      expect(client.closed, true);
      await Future<void>.delayed(Duration.zero);
      expect(client.aborted, true);
    },
  );
  test('SSE reconnects and requests reconciliation after an interrupted stream', () async {
    final clients = <EventClient>[];
    final api = DashboardApi(
      SyntheticAuth(),
      eventClient: () {
        final client = EventClient();
        clients.add(client);
        return client;
      },
    );
    final feed = api.subscribe('/live/events?session_ids=synthetic-session');
    final received = <String>[];
    final subscription = feed.events.listen(received.add);
    await Future<void>.delayed(Duration.zero);
    clients.single.body.add(utf8.encode('event: sync_required\ndata: {}\n\n'));
    await Future<void>.delayed(Duration.zero);
    await clients.single.body.close();
    await Future<void>.delayed(Duration.zero);
    await Future<void>.delayed(const Duration(milliseconds: 2100));
    await Future<void>.delayed(Duration.zero);
    // The same client issues a new request; each connection's first sync causes
    // authoritative snapshot/window recovery in LiveStore.
    expect(clients.single.requests.length, 2);
    clients.single.body.add(utf8.encode('event: sync_required\ndata: {}\n\n'));
    await Future<void>.delayed(Duration.zero);
    expect(received, ['sync_required', 'sync_required']);
    feed.close();
    await subscription.cancel();
    api.dispose();
  });
  test('SSE authorization revocation fails closed without delivering cached payloads', () async {
    final client = EventClient();
    final api = DashboardApi(SyntheticAuth(), eventClient: () => client);
    final feed = api.subscribe('/live/events?session_ids=synthetic-session');
    final errors = <Object>[];
    final subscription = feed.events.listen((_) {}, onError: errors.add);
    await Future<void>.delayed(Duration.zero);
    client.body.add(utf8.encode('event: access_revoked\ndata: {}\n\n'));
    await Future<void>.delayed(Duration.zero);
    expect((errors.single as ApiException).status, 403);
    expect(feed.connection.value, 'Offline');
    feed.close();
    await subscription.cancel();
    api.dispose();
  });
}
