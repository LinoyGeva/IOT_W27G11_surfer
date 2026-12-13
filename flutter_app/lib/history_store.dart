import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';

import 'api.dart';
import 'history_data.dart';
import 'preferences.dart';

/// Recordings load once in bounded pages. Playback never performs a data request.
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
  Json? snapshot, _manifest;
  DateTime? cursor, requested, commonStart, commonEnd, segmentStart, segmentEnd;
  DateTime? _anchor;
  Duration _anchorElapsed = Duration.zero;
  List<Json> chartRequests = [];
  Map<String, Json> charts = {};
  Map<String, String> chartErrors = {};
  Map<String, RecordedSession> _recordings = {};
  final _series = <String, Json>{};
  final _sizes = <String, int>{};
  EventFeed? _feed;
  StreamSubscription<String>? _events;
  Timer? _tick, _poll;
  int _generation = 0;
  DateTime? get start => segmentStart ?? commonStart;
  DateTime? get end => segmentEnd ?? commonEnd;
  Json get metrics => _manifest?['metrics'] as Json? ?? {};
  int get sampleCount => _recordings.values.fold(
    0,
    (count, recording) => count + recording.length,
  );
  static String chartKey(String id, String metric, int minutes) =>
      '$id:$metric:$minutes';
  bool _valid(int generation) =>
      !_disposed && active && generation == _generation;
  String query() => Uri(queryParameters: {'session_ids': ids.join(',')}).query;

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
      const Duration(milliseconds: 33),
      (_) => unawaited(tick()),
    );
    unawaited(refresh());
  }

  void _openFeed() {
    _closeFeed();
    if (!active || ids.isEmpty) return;
    final feed = _feed = api.subscribe('/history/events?${query()}');
    feed.connection.addListener(_connectionChanged);
    _events = feed.events.listen(
      (event) {
        if (event == 'sync_required') unawaited(refresh());
      },
      onError: (Object failure) {
        _generation++;
        loading = false;
        _clearPrivate();
        pause();
        error = failure.toString();
        unawaited(refresh());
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
    return value.isBefore(start!)
        ? start!
        : value.isAfter(end!)
        ? end!
        : value.toUtc();
  }

  void _reanchor() {
    _anchor = cursor;
    _anchorElapsed = _elapsed();
  }

  void play() {
    if (snapshot == null || cursor == null || end == null) return;
    if (!cursor!.isBefore(end!)) _show(start!);
    playing = true;
    _reanchor();
    notifyListeners();
  }

  void pause() {
    playing = false;
    notifyListeners();
  }

  void setRate(double value) {
    if (![0.25, 0.5, 1.0, 2.0, 4.0].contains(value)) return;
    rate = value;
    _reanchor();
    notifyListeners();
  }

  Future<void> tick() async {
    if (!active ||
        !playing ||
        _anchor == null ||
        end == null ||
        snapshot == null) {
      return;
    }
    var target = _anchor!.add(
      Duration(
        microseconds: ((_elapsed() - _anchorElapsed).inMicroseconds * rate)
            .round(),
      ),
    );
    if (!target.isBefore(end!)) {
      if (loop && segmentStart != null && segmentEnd != null) {
        target = start!.add(
          Duration(
            microseconds:
                target.difference(start!).inMicroseconds %
                end!.difference(start!).inMicroseconds,
          ),
        );
      } else {
        target = end!;
        playing = false;
      }
    }
    _show(target);
    notifyListeners();
  }

  Future<void> seek(DateTime value) async {
    playing = false;
    if (_manifest != null) _show(clamp(value));
    notifyListeners();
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
    if (cursor == null || focus == null || start == null || end == null) return;
    final at = _recordings[focus]?.step(
      cursor!,
      start!,
      end!,
      direction == 'next',
    );
    notice = at == null ? 'No $direction sample in this range.' : null;
    await seek(at ?? cursor!);
  }

  Future<void> setCharts(List<Json> requests) async {
    if (jsonEncode(requests) == jsonEncode(chartRequests)) return;
    chartRequests = requests.map(copyJson).toList();
    _updateCharts();
    notifyListeners();
  }

  Json? seriesFor(String id, String metric) {
    final recording = _recordings[id];
    if (recording == null ||
        !metrics.containsKey(metric) ||
        commonStart == null ||
        commonEnd == null) {
      return null;
    }
    final key = '$id:$metric';
    return _series.putIfAbsent(
      key,
      () => recording.series(
        metric,
        metrics[metric] as Json,
        commonStart!,
        commonEnd!,
        _manifest!['stream_policy'] as Json,
      ),
    );
  }

  void _updateCharts() {
    charts = {
      for (final request in chartRequests)
        for (final id in (request['ids'] as List).cast<String>().where(
          ids.contains,
        ))
          if (seriesFor(id, request['metric'] as String) != null)
            chartKey(
              id,
              request['metric'] as String,
              request['minutes'] as int,
            ): seriesFor(
              id,
              request['metric'] as String,
            )!,
    };
  }

  void _show(DateTime at) {
    if (_manifest == null || _recordings.isEmpty) return;
    cursor = at.toUtc();
    requested = cursor;
    snapshot = {
      'as_of': cursor!.toIso8601String(),
      'common_start': commonStart!.toIso8601String(),
      'common_end': commonEnd!.toIso8601String(),
      'stream_policy': _manifest!['stream_policy'],
      'items': [
        for (final item in (_manifest!['items'] as List).cast<Json>())
          if (ids.contains(item['metadata']['session']['session_id']))
            {
              'metadata': item['metadata'],
              'latest': _recordings[item['metadata']['session']['session_id']]!
                  .snapshot(
                    cursor!,
                    metrics,
                    _manifest!['stream_policy'] as Json,
                  ),
            },
      ],
    };
  }

  Future<void> remove(String id) async {
    playing = false;
    ids.remove(id);
    _recordings.remove(id);
    _sizes.remove(id);
    _series.clear();
    _generation++;
    loading = false;
    if (ids.isEmpty) {
      stop();
      notifyListeners();
      return;
    }
    if (cursor != null) _show(cursor!);
    _openFeed();
    await refresh();
  }

  Future<void> refresh({bool force = false}) async {
    if (!active || ids.isEmpty || loading && !force) return;
    final generation = ++_generation;
    loading = true;
    notifyListeners();
    try {
      final manifest = await api.request('GET', '/history/manifest?${query()}');
      if (!_valid(generation)) return;
      final recordings = <String, RecordedSession>{}, sizes = <String, int>{};
      final budget = _LoadBudget();
      for (final item in (manifest['items'] as List).cast<Json>()) {
        final metadata = item['metadata'] as Json,
            id = metadata['session']['session_id'] as String;
        if (!force && _recordings[id]?.version == item['data_version']) {
          recordings[id] = _recordings[id]!;
          sizes[id] = _sizes[id]!;
          budget.accept(recordings[id]!.length, sizes[id]!);
          continue;
        }
        final raw = <String, List<Json>>{};
        final bytesBefore = budget.bytes;
        for (final stream in historyStreams) {
          raw[stream] = await _loadStream(
            id,
            stream,
            metadata['session'] as Json,
            budget,
            generation,
          );
          if (!_valid(generation)) return;
        }
        recordings[id] = RecordedSession(item['data_version'] as String, raw);
        sizes[id] = budget.bytes - bytesBefore;
      }
      if (!_valid(generation)) return;
      final from = DateTime.parse(manifest['common_start'] as String),
          to = DateTime.parse(manifest['common_end'] as String);
      final changed =
          force ||
          _manifest == null ||
          commonStart != from ||
          commonEnd != to ||
          recordings.length != _recordings.length ||
          recordings.entries.any((e) => e.value != _recordings[e.key]);
      _recordings = recordings;
      _sizes
        ..clear()
        ..addAll(sizes);
      _manifest = manifest;
      commonStart = from;
      commonEnd = to;
      if (segmentStart != null &&
          (segmentStart!.isBefore(from) || segmentEnd!.isAfter(to))) {
        segmentStart = segmentEnd = null;
        loop = false;
        notice = 'The common range changed. Segment reset.';
      }
      if (changed) {
        _series.clear();
        _updateCharts();
      }
      _show(clamp(cursor ?? initialCursor ?? from));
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

  Future<List<Json>> _loadStream(
    String id,
    String stream,
    Json session,
    _LoadBudget budget,
    int generation,
  ) async {
    final unique = <String, Json>{};
    var from = DateTime.parse(session['started_at'] as String);
    final end = DateTime.parse(session['ended_at'] as String);
    while (true) {
      final to = from.add(const Duration(hours: 24)).isAfter(end)
          ? end
          : from.add(const Duration(hours: 24));
      String? after;
      final cursors = <String>{};
      do {
        if (!_valid(generation)) return [];
        budget.request();
        final page = await api.request(
          'GET',
          '/sessions/$id/samples?${Uri(queryParameters: {'stream': stream, 'from': from.toIso8601String(), 'to': to.toIso8601String(), 'limit': '2000', 'cursor': ?after}).query}',
        );
        if (!_valid(generation)) return [];
        final rows = (page['items'] as List).cast<Json>();
        budget.accept(rows.length, utf8.encode(jsonEncode(rows)).length);
        for (final row in rows) {
          unique[row['sample_id'] as String] = row;
        }
        after = page['next_cursor'] as String?;
        if (after != null && !cursors.add(after)) {
          throw const ApiException(
            'History pagination did not advance. Refresh records.',
          );
        }
      } while (after != null);
      if (!to.isBefore(end)) break;
      from = to; // Inclusive boundaries are deduplicated by original sample ID.
    }
    return unique.values.toList();
  }

  Future<void> _failed(Object failure, int generation) async {
    playing = false;
    error = failure.toString();
    transport = 'Offline';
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
        notice = 'Unavailable sessions were removed.';
        _openFeed();
        if (ids.isNotEmpty) {
          loading = false;
          unawaited(refresh());
        }
      }
    }
  }

  void _clearPrivate() {
    snapshot = null;
    charts = {};
    chartErrors = {};
    _manifest = null;
    _recordings = {};
    _series.clear();
    _sizes.clear();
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

class _LoadBudget {
  int rows = 0, bytes = 0, requests = 0;
  void request() {
    requests++;
    _check();
  }

  void accept(int count, int size) {
    rows += count;
    bytes += size;
    _check();
  }

  void _check() {
    if (rows > 250000 || bytes > 64 * 1024 * 1024 || requests > 1000) {
      throw const ApiException(
        'These recordings exceed the browser loading limit (250,000 samples / 64 MB). Select fewer sessions. No partial data is displayed.',
      );
    }
  }
}
