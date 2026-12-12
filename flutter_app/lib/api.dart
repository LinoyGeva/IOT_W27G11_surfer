import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter/foundation.dart';
import 'package:http/http.dart' as http;

typedef Json = Map<String, dynamic>;

class ApiException implements Exception {
  const ApiException(this.message, {this.status = 0, this.code = ''});
  final String message;
  final int status;
  final String code;
  @override
  String toString() => message;
}

class DashboardApi {
  DashboardApi(
    this.auth, {
    http.Client? client,
    http.Client Function()? eventClient,
  }) : _client = client ?? http.Client(),
       _eventClient = eventClient ?? http.Client.new;
  final FirebaseAuth auth;
  final http.Client _client;
  final http.Client Function() _eventClient;
  final _changes = StreamController<void>.broadcast();
  final connection = ValueNotifier<String>('Connecting');
  EventFeed? _groupFeed;
  StreamSubscription<String>? _groupSubscription;
  VoidCallback? _connectionListener;
  Stream<void> get changes => _changes.stream;
  static const base = String.fromEnvironment(
    'API_BASE_URL',
    defaultValue: '/api/v1',
  );

  Future<Json> request(String method, String path, [Json? body]) async {
    final user = auth.currentUser;
    if (user == null) {
      throw const ApiException('Please sign in again.', status: 401);
    }
    try {
      final request = http.Request(method, Uri.parse('$base$path'));
      request.headers['Authorization'] = 'Bearer ${await user.getIdToken()}';
      if (body != null) {
        request.headers['Content-Type'] = 'application/json';
        request.body = jsonEncode(body);
      }
      final response = await http.Response.fromStream(
        await _client.send(request).timeout(const Duration(seconds: 15)),
      ).timeout(const Duration(seconds: 15));
      if (auth.currentUser?.uid != user.uid) {
        throw const ApiException('The signed-in account changed.', status: 401);
      }
      final data = jsonDecode(response.body) as Json;
      if (response.statusCode >= 400) {
        throw ApiException(
          data['message'] as String? ?? 'Please retry.',
          status: response.statusCode,
          code: data['code'] as String? ?? '',
        );
      }
      return data;
    } on ApiException {
      rethrow;
    } catch (_) {
      throw const ApiException(
        'Unable to reach AeroVision. Check your connection and retry.',
      );
    }
  }

  Future<List<Json>> list(String path) async {
    final result = <Json>[];
    String? cursor;
    do {
      final page = await request(
        'GET',
        '$path${cursor == null ? '' : '${path.contains('?') ? '&' : '?'}cursor=${Uri.encodeQueryComponent(cursor)}'}',
      );
      result.addAll((page['items'] as List).cast<Json>());
      cursor = page['next_cursor'] as String?;
    } while (cursor != null);
    return result;
  }

  EventFeed subscribe(String path) =>
      _AuthenticatedEvents(auth, '$base$path', _eventClient());

  void startUpdates() {
    stopUpdates();
    final feed = _groupFeed = subscribe('/groups/events');
    void status() => connection.value = feed.connection.value;
    _connectionListener = status;
    feed.connection.addListener(status);
    _groupSubscription = feed.events.listen((event) {
      if (event == 'sync_required') _changes.add(null);
    }, onError: (Object error) => _changes.addError(error));
  }

  void stopUpdates() {
    final feed = _groupFeed;
    if (feed != null && _connectionListener != null) {
      feed.connection.removeListener(_connectionListener!);
    }
    unawaited(_groupSubscription?.cancel());
    _groupFeed?.close();
    _groupFeed = null;
  }

  void dispose() {
    stopUpdates();
    _client.close();
    unawaited(_changes.close());
    connection.dispose();
  }
}

abstract class EventFeed {
  Stream<String> get events;
  ValueNotifier<String> get connection;
  void close();
}

/// Header-authenticated SSE with a bounded parser and cancellable reconnects.
class _AuthenticatedEvents implements EventFeed {
  _AuthenticatedEvents(this.auth, this.url, this._client) {
    unawaited(_follow());
  }
  final FirebaseAuth auth;
  final String url;
  final http.Client _client;
  final _events = StreamController<String>();
  @override
  final connection = ValueNotifier<String>('Connecting');
  @override
  Stream<String> get events => _events.stream;
  bool _closed = false;
  Timer? _retry;
  Completer<void>? _waiting;
  Completer<void>? _requestAbort;

  Future<void> _follow() async {
    final uid = auth.currentUser?.uid;
    var failures = 0;
    while (!_closed && uid != null && auth.currentUser?.uid == uid) {
      _requestAbort = Completer<void>();
      try {
        connection.value = failures == 0 ? 'Connecting' : 'Reconnecting';
        final request = http.AbortableRequest(
          'GET',
          Uri.parse(url),
          abortTrigger: _requestAbort!.future,
        );
        request.headers['Authorization'] =
            'Bearer ${await auth.currentUser!.getIdToken()}';
        final response = await _client
            .send(request)
            .timeout(const Duration(seconds: 15));
        if (_closed) return;
        if (response.statusCode != 200) {
          await response.stream.drain<void>().timeout(
            const Duration(seconds: 5),
          );
        }
        if ([401, 403, 404].contains(response.statusCode)) {
          throw ApiException(
            'Your access changed. Refresh your selection.',
            status: response.statusCode,
          );
        }
        if (response.statusCode != 200) {
          throw const ApiException('Live updates are unavailable.');
        }
        if (!(response.headers['content-type'] ?? '').contains(
          'text/event-stream',
        )) {
          throw const ApiException('Live updates are unavailable.');
        }
        connection.value = 'Connected';
        failures = 0;
        var event = '';
        await for (final line
            in response.stream
                .timeout(const Duration(seconds: 12))
                .transform(utf8.decoder)
                .transform(const LineSplitter())) {
          if (_closed || auth.currentUser?.uid != uid) return;
          if (line.length > 4096) {
            throw const ApiException('Invalid event stream.');
          }
          if (line.startsWith('event: ')) event = line.substring(7);
          if (line.isEmpty) {
            if (event == 'access_revoked') {
              throw const ApiException(
                'Your access changed. Refresh your selection.',
                status: 403,
              );
            }
            if (event.isNotEmpty) _events.add(event);
            event = '';
          }
        }
      } catch (failure) {
        if (_closed) return;
        if (failure is ApiException &&
            [401, 403, 404].contains(failure.status)) {
          _events.addError(failure);
          connection.value = 'Offline';
          return;
        }
        failures++;
      } finally {
        if (_requestAbort?.isCompleted == false) _requestAbort!.complete();
        _requestAbort = null;
      }
      if (_closed) return;
      connection.value = failures >= 3 ? 'Offline' : 'Reconnecting';
      _waiting = Completer<void>();
      _retry = Timer(
        Duration(seconds: min(2 * (1 << min(failures, 4)), 30)),
        () => _waiting?.complete(),
      );
      await _waiting!.future;
    }
  }

  @override
  void close() {
    if (_closed) return;
    _closed = true;
    if (_requestAbort?.isCompleted == false) _requestAbort!.complete();
    _client.close();
    _retry?.cancel();
    if (_waiting?.isCompleted == false) _waiting!.complete();
    unawaited(_events.close());
    connection.dispose();
  }
}
