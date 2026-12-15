import 'dart:async';
import 'dart:collection';

import 'package:flutter/foundation.dart';

import 'api.dart';
import 'preferences.dart';

class LogsStore extends ChangeNotifier {
  LogsStore(
    this.api, {
    required this.live,
    required Json defaults,
    DateTime Function()? now,
  }) {
    final clock = (now ?? DateTime.now)().toUtc();
    filters = {
      'levels': List<String>.from(defaults['level_filters'] as List),
      'session_scope': 'all',
      if (!live) ...{
        'time_basis': 'occurred_at',
        'from': clock.subtract(const Duration(days: 1)).toIso8601String(),
        'to': clock.toIso8601String(),
      },
    };
  }
  final DashboardApi api;
  final bool live;
  late Json filters;
  Json options = {};
  List<Json> rows = [];
  Json? selected;
  String transport = 'Connecting';
  String? error, nextCursor, _cursor, _syncAt;
  bool active = false,
      loading = false,
      current = false,
      paused = false,
      _disposed = false;
  int pendingCount = 0, _generation = 0, viewVersion = 0;
  Set<String> _boundaryIds = {};
  String? _pauseCursor, _pauseAt;
  Set<String> _pauseIds = {};
  EventFeed? _feed;
  StreamSubscription<String>? _events;
  Timer? _poll;
  bool _valid(int generation) =>
      active && !_disposed && generation == _generation;
  String query(String mode, {String? after, String? since, int limit = 100}) =>
      Uri(
        queryParameters: {
          'mode': mode,
          'limit': '$limit',
          for (final entry in filters.entries)
            if (entry.key == 'levels')
              'levels': (entry.value as List).join(',')
            else if (entry.value != null && entry.value != '')
              entry.key: '${entry.value}',
          'cursor': ?after,
          'since': ?since,
        },
      ).query;
  void start() {
    if (active || _disposed) return;
    active = true;
    if (live) _connect();
    _poll = Timer.periodic(
      const Duration(seconds: 5),
      (_) => unawaited(live ? refresh() : _checkAccess()),
    );
    unawaited(refresh());
  }

  void _connect() {
    _closeFeed();
    if (!active || !live) return;
    final feed = _feed = api.subscribe('/logs/events');
    feed.connection.addListener(_connection);
    _events = feed.events.listen(
      (event) {
        if (event == 'sync_required') unawaited(refresh());
      },
      onError: (Object failure) {
        _generation++;
        loading = false;
        _clear();
        error = failure.toString();
        current = false;
        transport = 'Offline';
        notifyListeners();
        unawaited(refresh());
      },
    );
  }

  void _connection() {
    if (_disposed) return;
    transport = _feed?.connection.value ?? 'Offline';
    if (transport != 'Connected') current = false;
    notifyListeners();
  }

  void _closeFeed() {
    _feed?.connection.removeListener(_connection);
    unawaited(_events?.cancel());
    _feed?.close();
    _feed = null;
  }

  Future<void> apply(Json next) async {
    _generation++;
    loading = false;
    _clear();
    filters = copyJson(next);
    await refresh();
  }

  Future<void> reloadLatest() async {
    _generation++;
    loading = false;
    _clear();
    await refresh();
  }

  void select(Json log) {
    selected = copyJson(log);
    notifyListeners();
  }

  void pause() {
    if (!live || paused || _cursor == null || loading) return;
    paused = true;
    pendingCount = 0;
    _pauseCursor = _cursor;
    _pauseAt = _syncAt;
    _pauseIds = {..._boundaryIds};
    notifyListeners();
  }

  Future<void> resume() async {
    if (!paused || _pauseCursor == null) return;
    await _run((generation) async {
      final delta = await _delta(generation, _pauseCursor!, _pauseAt, {
        ..._pauseIds,
      });
      if (!_valid(generation)) return;
      _merge(delta.tail);
      _commit(delta);
      paused = false;
      pendingCount = 0;
      _pauseCursor = null;
      _pauseIds.clear();
    }, force: true);
  }

  Future<void> refresh() async {
    if (!live && rows.isNotEmpty) {
      return; // Historical pages change only through explicit controls.
    }
    await _run((generation) async {
      if (options.isEmpty) {
        final result = await api.request('GET', '/logs/options');
        if (!_valid(generation)) return;
        options = result;
      }
      if (!live) {
        await _history(generation, null);
        return;
      }
      if (_cursor == null) {
        final initial = <Json>[];
        String? after, checkpoint, at;
        for (
          var page = 0;
          page < (options['max_catchup_pages'] as int);
          page++
        ) {
          final result = await api.request(
            'GET',
            '/logs?${query('live', after: after, limit: 100 - initial.length)}',
          );
          if (!_valid(generation)) return;
          initial.addAll((result['items'] as List).cast<Json>());
          checkpoint ??= result['sync_cursor'] as String;
          at ??= result['sync_at'] as String;
          after = result['next_cursor'] as String?;
          if (initial.length >= 100 || after == null) break;
          if (page == (options['max_catchup_pages'] as int) - 1) {
            throw const ApiException(
              'Too many log candidates. Narrow the filters.',
            );
          }
        }
        final boundary = initial
            .where((row) => row['uploaded_at'] == at)
            .map((row) => row['log_id'] as String)
            .toSet();
        final delta = await _delta(
          generation,
          checkpoint!,
          at,
          boundary,
          warmup: true,
        );
        if (!_valid(generation)) return;
        rows = initial;
        _merge(delta.tail);
        _commit(delta);
      } else {
        final delta = await _delta(generation, _cursor!, _syncAt, {
          ..._boundaryIds,
        });
        if (!_valid(generation)) return;
        if (paused) {
          pendingCount += delta.count;
        } else {
          _merge(delta.tail);
        }
        _commit(delta);
      }
    });
  }

  Future<void> search() async {
    if (live) {
      await reloadLatest();
      return;
    }
    await _run((generation) => _history(generation, null), force: true);
  }

  Future<void> nextPage() async {
    if (live || nextCursor == null || loading) return;
    final next = nextCursor;
    await _run((generation) => _history(generation, next));
  }

  Future<void> _history(int generation, String? after) async {
    final resultRows = <Json>[];
    String? cursor = after;
    final max = (options['max_catchup_pages'] as int? ?? 1000);
    for (var page = 0; page < max; page++) {
      final result = await api.request(
        'GET',
        '/logs?${query('history', after: cursor, limit: 100 - resultRows.length)}',
      );
      if (!_valid(generation)) return;
      resultRows.addAll((result['items'] as List).cast<Json>());
      cursor = result['next_cursor'] as String?;
      if (resultRows.length >= 100 || cursor == null) {
        rows = resultRows;
        nextCursor = cursor;
        viewVersion++;
        return;
      }
    }
    throw const ApiException(
      'Too many log candidates. Choose a narrower historical range or filter.',
    );
  }

  Future<_Delta> _delta(
    int generation,
    String since,
    String? oldAt,
    Set<String> seen, {
    bool warmup = false,
  }) async {
    String? after, checkpoint, at;
    final tail = ListQueue<Json>(), batchIds = <String>{};
    Set<String> boundary = {};
    var count = 0;
    final max = options['max_catchup_pages'] as int;
    for (var page = 0; page < max; page++) {
      final result = await api.request(
        'GET',
        '/logs?${query('catchup', after: after, since: since)}',
      );
      if (!_valid(generation)) return _Delta.empty();
      checkpoint ??= result['sync_cursor'] as String;
      at ??= result['sync_at'] as String;
      if (page == 0 && at == oldAt) boundary = {...seen};
      for (final row in (result['items'] as List).cast<Json>()) {
        final id = row['log_id'] as String;
        if (row['uploaded_at'] == at) boundary.add(id);
        if (!batchIds.add(id) ||
            row['uploaded_at'] == oldAt && (warmup || seen.contains(id))) {
          continue;
        }
        count++;
        tail.add(row);
        if (tail.length > 1000) tail.removeFirst();
      }
      if (batchIds.length > (options['max_boundary_ids'] as int) ||
          boundary.length > (options['max_boundary_ids'] as int)) {
        throw const ApiException(
          'Too many missed logs. Narrow filters or Reload latest 100; older logs remain in History.',
        );
      }
      after = result['next_cursor'] as String?;
      if (after == null) {
        return _Delta(tail.toList(), count, checkpoint, at, boundary);
      }
    }
    throw const ApiException(
      'Catch-up is incomplete. Narrow filters or Reload latest 100; older logs remain in History.',
    );
  }

  void _merge(List<Json> incoming) {
    final byId = {
      for (final row in rows) row['log_id'] as String: row,
      for (final row in incoming) row['log_id'] as String: row,
    };
    rows = byId.values.toList()
      ..sort((a, b) {
        final time = DateTime.parse(b['uploaded_at'] as String)
            .compareTo(DateTime.parse(a['uploaded_at'] as String));
        return time == 0
            ? (b['log_id'] as String).compareTo(a['log_id'] as String)
            : time;
      });
    if (rows.length > 1000) rows = rows.sublist(0, 1000);
  }

  void _commit(_Delta delta) {
    _cursor = delta.cursor;
    _syncAt = delta.at;
    _boundaryIds = delta.boundary;
  }

  Future<void> _run(
    Future<void> Function(int) action, {
    bool force = false,
  }) async {
    if (!active || loading && !force) return;
    final generation = ++_generation;
    loading = true;
    current = false;
    notifyListeners();
    try {
      await action(generation);
      if (!_valid(generation)) return;
      error = null;
      current = true;
      if (transport != 'Connected') transport = 'Connected · polling';
    } on ApiException catch (failure) {
      if (!_valid(generation)) return;
      error = failure.message;
      current = false;
      if ([401, 403, 404].contains(failure.status)) {
        _clear();
        _closeFeed();
      }
      transport = 'Offline';
    } catch (_) {
      if (_valid(generation)) {
        error = 'Unable to update logs. Retry when connected.';
        current = false;
        transport = 'Offline';
      }
    } finally {
      if (_valid(generation)) {
        loading = false;
        notifyListeners();
      }
    }
  }

  Future<void> _checkAccess() async {
    if (!active || loading) return;
    final generation = _generation;
    try {
      await api.request('GET', '/logs/options');
    } on ApiException catch (failure) {
      if (!_valid(generation)) return;
      error = failure.message;
      current = false;
      transport = 'Offline';
      if ([401, 403, 404].contains(failure.status)) _clear();
      notifyListeners();
    } catch (_) {}
  }

  void _clear() {
    viewVersion++;
    _pauseAt = null;
    rows = [];
    selected = null;
    nextCursor = null;
    _cursor = null;
    _syncAt = null;
    _boundaryIds.clear();
    _pauseIds.clear();
    _pauseCursor = null;
    paused = false;
    pendingCount = 0;
  }

  void stop() {
    active = false;
    _generation++;
    loading = false;
    current = false;
    _poll?.cancel();
    _closeFeed();
    _clear();
  }

  @override
  void dispose() {
    stop();
    _disposed = true;
    super.dispose();
  }
}

class _Delta {
  _Delta(this.tail, this.count, this.cursor, this.at, this.boundary);
  _Delta.empty() : tail = [], count = 0, cursor = '', at = '', boundary = {};
  final List<Json> tail;
  final int count;
  final String cursor, at;
  final Set<String> boundary;
}
