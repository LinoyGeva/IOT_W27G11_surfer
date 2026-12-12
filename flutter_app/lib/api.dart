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
  DashboardApi(this.auth);
  final FirebaseAuth auth;
  final _client = http.Client();
  final _changes = StreamController<void>.broadcast();
  final connection = ValueNotifier<String>('Connecting');
  http.Client? _eventsClient;
  int _generation = 0;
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

  void startUpdates() {
    stopUpdates();
    final generation = _generation;
    final client = _eventsClient = http.Client();
    unawaited(_follow(client, generation));
  }

  Future<void> _follow(http.Client client, int generation) async {
    var backoff = 2;
    String? lastId;
    while (generation == _generation && auth.currentUser != null) {
      try {
        connection.value = 'Connecting';
        final request = http.Request('GET', Uri.parse('$base/groups/events'));
        request.headers['Authorization'] =
            'Bearer ${await auth.currentUser!.getIdToken()}';
        if (lastId != null) request.headers['Last-Event-ID'] = lastId;
        final response = await client
            .send(request)
            .timeout(const Duration(seconds: 15));
        if (generation != _generation) return;
        if (response.statusCode == 401 || response.statusCode == 404) {
          throw const ApiException(
            'Your account access changed. Please sign in again.',
            status: 401,
          );
        }
        if (response.statusCode != 200) {
          throw const ApiException('Live updates are unavailable.');
        }
        connection.value = 'Connected';
        backoff = 2;
        var event = '';
        await for (final line
            in response.stream
                .transform(utf8.decoder)
                .transform(const LineSplitter())) {
          if (generation != _generation) return;
          if (line.startsWith('id: ')) lastId = line.substring(4);
          if (line.startsWith('event: ')) event = line.substring(7);
          if (line.isEmpty) {
            if (event == 'access_revoked') {
              throw const ApiException(
                'Your account access changed. Please sign in again.',
                status: 401,
              );
            }
            if (event == 'sync_required') _changes.add(null);
            event = '';
          }
        }
      } catch (error) {
        if (generation != _generation) return;
        if (error is ApiException && error.status == 401) {
          _changes.addError(error);
          return;
        }
        backoff = min(backoff * 2, 30);
      }
      if (generation != _generation) return;
      connection.value = 'Reconnecting';
      await Future<void>.delayed(Duration(seconds: backoff));
    }
  }

  void stopUpdates() {
    _generation++;
    _eventsClient?.close();
    _eventsClient = null;
  }

  void dispose() {
    stopUpdates();
    _client.close();
    unawaited(_changes.close());
    connection.dispose();
  }
}
