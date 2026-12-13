import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';

import 'api.dart';
import 'preferences.dart';

/// One monotonic playback clock, atomic snapshot/chart publication and bounded caches.
class HistoryStore extends ChangeNotifier {
  HistoryStore(
    this.api,
    List<String> selection, {
    this.initialCursor,
    Duration Function()? elapsed,
  }) : ids = [...selection] {
    final watch = Stopwatch()..start();
    _elapsed = elapsed ?? (() => watch.elapsed);
  }
  final DashboardApi api;
  final DateTime? initialCursor;
  late final Duration Function() _elapsed;
  List<String> ids;
  String? focus, error, notice;
  String transport = 'Connecting';
  bool active = false,
      loading = false,
      playing = false,
      loop = false,
      _disposed = false;
  double rate = 1;
  Json? snapshot;
  DateTime? cursor, requested, commonStart, commonEnd, segmentStart, segmentEnd;
  DateTime? _anchor;
  Duration _anchorElapsed = Duration.zero;
  List<Json> chartRequests = [];
  Map<String, Json> charts = {};
  Map<String, String> chartErrors = {};
  final _cache = <String, Json>{};
  EventFeed? _feed;
  StreamSubscription<String>? _events;
  Timer? _tick, _poll;
  int _generation = 0;
  DateTime? get start => segmentStart ?? commonStart;
  DateTime? get end => segmentEnd ?? commonEnd;
  static String chartKey(String id, String metric, int minutes) =>
      '$id:$metric:$minutes';
  bool _valid(int generation) =>
      !_disposed && active && generation == _generation;
  String query([DateTime? at]) => Uri(
    queryParameters: {
      'session_ids': ids.join(','),
      if (at != null) 'at': at.toUtc().toIso8601String(),
    },
  ).query;

  void startWatching() {
    if (_disposed || active || ids.isEmpty) return;
    active = true;
    focus ??= ids.first;
    _openFeed();
    _poll = Timer.periodic(
      const Duration(seconds: 5),
      (_) => unawaited(refresh()),
    );
    _tick = Timer.periodic(
      const Duration(milliseconds: 250),
      (_) => unawaited(tick()),
    );
    unawaited(_load(cursor ?? initialCursor, revalidateRange: true));
  }

  void _openFeed() {
    _closeFeed();
    if (!active || ids.isEmpty) return;
    final feed = _feed = api.subscribe('/history/events?${query()}');
    feed.connection.addListener(_connectionChanged);
    _events = feed.events.listen(
      (event) {
        if (event == 'sync_required') {
          // A reconnect or a buffered upload can change already viewed history.
          unawaited(refresh());
        }
      },
      onError: (Object failure) {
        _clearPrivate();
        pause();
        error = failure.toString();
        unawaited(_load(cursor, revalidateRange: true));
      },
    );
  }

  void _connectionChanged() {
    if (_disposed) return;
    transport = _feed?.connection.value ?? 'Offline';
    notifyListeners();
  }

  void _closeFeed() {
    _feed?.connection.removeListener(_connectionChanged);
    unawaited(_events?.cancel());
    _feed?.close();
    _feed = null;
  }

  DateTime clamp(DateTime value) {
    if (start == null || end == null) return value.toUtc();
    if (value.isBefore(start!)) return start!;
    if (value.isAfter(end!)) return end!;
    return value.toUtc();
  }

  void _reanchor() {
    _anchor = cursor;
    _anchorElapsed = _elapsed();
  }

  void play() {
    if (loading || cursor == null || start == null || end == null) return;
    playing = true;
    if (!cursor!.isBefore(end!)) {
      unawaited(
        _load(start).then((_) {
          if (playing) _reanchor();
        }),
      );
    }
    _reanchor();
    notifyListeners();
  }

  void pause() {
    if (playing && loading) {
      _generation++;
      loading = false;
      requested = cursor;
    }
    playing = false;
    notifyListeners();
  }

  void setRate(double value) {
    if (![0.25, 0.5, 1.0, 2.0, 4.0].contains(value)) return;
    if (playing && loading) {
      _generation++;
      loading = false;
      requested = cursor;
    }
    rate = value;
    _reanchor();
    notifyListeners();
  }

  Future<void> tick() async {
    if (!active || !playing || loading || _anchor == null || end == null) {
      return;
    }
    final micros = ((_elapsed() - _anchorElapsed).inMicroseconds * rate)
        .round();
    var target = _anchor!.add(Duration(microseconds: micros));
    if (!target.isBefore(end!)) {
      if (loop && segmentStart != null && segmentEnd != null) {
        final length = end!.difference(start!).inMicroseconds;
        target = start!.add(
          Duration(
            microseconds: target.difference(start!).inMicroseconds % length,
          ),
        );
      } else {
        target = end!;
        playing = false;
      }
    }
    await _load(target);
  }

  Future<void> seek(DateTime value) {
    pause();
    return _load(clamp(value), clearDisplay: true);
  }

  Future<void> jump(int seconds) async {
    if (cursor != null) await seek(cursor!.add(Duration(seconds: seconds)));
  }

  void setSegment(DateTime from, DateTime to) {
    if (commonStart == null ||
        commonEnd == null ||
        from.isBefore(commonStart!) ||
        to.isAfter(commonEnd!) ||
        !from.isBefore(to)) {
      throw const FormatException(
        'Choose a positive segment within the common range.',
      );
    }
    segmentStart = from.toUtc();
    segmentEnd = to.toUtc();
    unawaited(seek(clamp(cursor ?? from)));
  }

  void resetRange() {
    segmentStart = segmentEnd = null;
    loop = false;
    pause();
  }

  Future<void> step(String direction) async {
    if (cursor == null || focus == null) return;
    pause();
    final generation = ++_generation;
    loading = true;
    notifyListeners();
    try {
      final result = await api.request(
        'GET',
        '/history/step?${query(cursor)}&focus=$focus&direction=$direction',
      );
      if (!_valid(generation)) return;
      notice = result['moved'] == true
          ? 'Sample stream: ${result['stream']}'
          : 'No $direction sample in this range.';
      await seek(DateTime.parse(result['at'] as String));
    } catch (failure) {
      if (_valid(generation)) await _failed(failure, generation);
    } finally {
      if (_valid(generation)) {
        loading = false;
        notifyListeners();
      }
    }
  }

  Future<void> setCharts(List<Json> requests) async {
    if (jsonEncode(requests) == jsonEncode(chartRequests)) return;
    chartRequests = requests.map(copyJson).toList();
    await _load(cursor, clearDisplay: true);
  }

  Future<void> refresh() async {
    if (loading || !active) return;
    await _load(cursor, revalidateRange: true);
  }

  Future<void> remove(String id) async {
    pause();
    ids.remove(id);
    _clearPrivate();
    _generation++;
    if (ids.isEmpty) {
      stop();
      notifyListeners();
      return;
    }
    _openFeed();
    await _load(cursor, revalidateRange: true);
  }

  Future<void> _load(
    DateTime? target, {
    bool clearDisplay = false,
    bool revalidateRange = false,
  }) async {
    if (!active || ids.isEmpty) return;
    final generation = ++_generation;
    loading = true;
    requested = target;
    if (clearDisplay) {
      snapshot = null;
      charts = {};
    }
    notifyListeners();
    try {
      var result = await api.request(
        'GET',
        '/history/snapshot?${query(revalidateRange ? null : target)}',
      );
      if (!_valid(generation)) return;
      final from = DateTime.parse(result['common_start'] as String),
          to = DateTime.parse(result['common_end'] as String);
      if (revalidateRange && target != null) {
        final bounded = target.isBefore(from)
            ? from
            : target.isAfter(to)
            ? to
            : target;
        if (bounded != DateTime.parse(result['as_of'] as String)) {
          result = await api.request(
            'GET',
            '/history/snapshot?${query(bounded)}',
          );
          if (!_valid(generation)) return;
        }
      }
      final at = DateTime.parse(result['as_of'] as String);
      final nextCharts = <String, Json>{}, nextCache = <String, Json>{};
      final failures = <String, String>{};
      for (final request in chartRequests.map(copyJson)) {
        final metric = request['metric'] as String,
            minutes = request['minutes'] as int;
        final width = Duration(minutes: minutes).inMicroseconds;
        final span = to.difference(from).inMicroseconds;
        final position = at
            .difference(from)
            .inMicroseconds
            .clamp(0, span > 0 ? span - 1 : 0);
        final left = from.add(
          Duration(microseconds: position ~/ width * width),
        );
        final right = left.add(Duration(minutes: minutes)).isAfter(to)
            ? to
            : left.add(Duration(minutes: minutes));
        for (final id in (request['ids'] as List).cast<String>().where(
          ids.contains,
        )) {
          final key = chartKey(id, metric, minutes);
          if (nextCharts.containsKey(key) || failures.containsKey(key)) {
            continue;
          }
          final path =
              '/sessions/$id/series?${Uri(queryParameters: {'metric': metric, 'from': left.toIso8601String(), 'to': right.toIso8601String()}).query}';
          try {
            final data =
                (!revalidateRange ? _cache[path] : null) ??
                await api.request('GET', path);
            if (!_valid(generation)) return;
            nextCharts[key] = data;
            nextCache[path] = data;
          } on ApiException catch (failure) {
            if ([401, 403, 404].contains(failure.status)) rethrow;
            failures[key] = failure.message;
          }
        }
      }
      if (!_valid(generation)) return;
      commonStart = from;
      commonEnd = to;
      if (segmentStart != null &&
          (segmentStart!.isBefore(from) || segmentEnd!.isAfter(to))) {
        segmentStart = segmentEnd = null;
        loop = false;
        notice = 'The common range changed. Segment reset.';
      }
      snapshot = result;
      cursor = at;
      requested = at;
      charts = nextCharts;
      chartErrors = failures;
      _cache
        ..clear()
        ..addAll(nextCache);
      error = null;
      if (transport != 'Connected') transport = 'Connected · polling';
    } catch (failure) {
      if (_valid(generation)) await _failed(failure, generation);
    } finally {
      if (_valid(generation)) {
        loading = false;
        notifyListeners();
      }
    }
  }

  Future<void> _failed(Object failure, int generation) async {
    playing = false;
    error = failure.toString();
    transport = 'Offline';
    // Never leave measurements visible after an authorization failure.
    _clearPrivate();
    notifyListeners();
    if (failure is ApiException && [401, 403, 404].contains(failure.status)) {
      final allowed = <String>[];
      if (failure.status != 401) {
        for (final id in ids) {
          try {
            await api.request('GET', '/sessions/$id');
            if (!_valid(generation)) return;
            allowed.add(id);
          } on ApiException catch (check) {
            if (![403, 404].contains(check.status)) return;
          }
        }
      }
      if (!_valid(generation)) return;
      final changed = allowed.length != ids.length;
      ids = allowed;
      if (changed) {
        notice = 'Unavailable sessions were removed. Access is rechecked before playback.';
        _openFeed();
        if (ids.isNotEmpty) unawaited(_load(cursor, revalidateRange: true));
      }
    }
  }

  void _clearPrivate() {
    snapshot = null;
    charts = {};
    chartErrors = {};
    _cache.clear();
  }

  void stop() {
    active = false;
    playing = false;
    loading = false;
    _generation++;
    _tick?.cancel();
    _poll?.cancel();
    _closeFeed();
    _clearPrivate();
  }

  @override
  void dispose() {
    stop();
    _disposed = true;
    super.dispose();
  }
}
