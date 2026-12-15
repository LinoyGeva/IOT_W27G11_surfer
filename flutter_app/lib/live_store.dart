import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';

import 'api.dart';
import 'preferences.dart';

/// Only the current bounded chart window and one frozen display are retained.
class LiveStore extends ChangeNotifier {
  LiveStore(
    this.api,
    List<String> selection, {
    this.windowMinutes = 5,
    DateTime Function()? clock,
  }) : ids = [...selection],
       now = clock ?? DateTime.now;
  final DashboardApi api;
  final DateTime Function() now;
  List<String> ids;
  int windowMinutes;
  List<Json>? chartRequests;
  static String chartKey(String id, String metric, int minutes) =>
      '$id:$metric:$minutes';
  Future<void> setCharts(List<Json> requests) async {
    if (jsonEncode(requests) == jsonEncode(chartRequests)) return;
    chartRequests = requests.map(copyJson).toList();
    await refresh(force: true);
  }

  String metric = 'speed', transport = 'Connecting';
  String? error, notice;
  bool loading = false, current = false, active = false, _disposed = false;
  Json? snapshot, frozenSnapshot;
  Map<String, Json> charts = {}, frozenCharts = {};
  Map<String, String> chartErrors = {};
  DateTime? _acceptedAt;
  Duration _clockOffset = Duration.zero;
  EventFeed? _feed;
  StreamSubscription<String>? _events;
  Timer? _poll, _age;
  int _generation = 0;
  bool get frozen => frozenSnapshot != null;
  Json? get display => frozenSnapshot ?? snapshot;
  Map<String, Json> get displayCharts => frozen ? frozenCharts : charts;
  DateTime get cursor => frozen
      ? DateTime.parse(frozenSnapshot!['as_of'] as String)
      : now().toUtc().add(_clockOffset);

  void start() {
    if (_disposed || active) return;
    active = true;
    transport = 'Connecting';
    _openFeed();
    _poll = Timer.periodic(
      const Duration(seconds: 5),
      (_) => unawaited(refresh()),
    );
    _age = Timer.periodic(const Duration(seconds: 1), (_) {
      if (!_disposed && active) notifyListeners();
    });
    unawaited(refresh());
  }

  void _openFeed() {
    _closeFeed();
    if (!active || ids.isEmpty) return;
    final feed = _feed = api.subscribe(
      '/live/events?session_ids=${ids.join(',')}',
    );
    feed.connection.addListener(_transportChanged);
    _events = feed.events.listen(
      (event) {
        if (event == 'sync_required' || event == 'session_ended') {
          unawaited(refresh());
        }
      },
      onError: (Object failure) {
        _clearPrivate();
        error = failure.toString();
        current = false;
        unawaited(refresh(force: true));
      },
    );
  }

  void _transportChanged() {
    if (_disposed) return;
    final feedState = _feed?.connection.value ?? 'Offline';
    final recentRead =
        _acceptedAt != null &&
        now().toUtc().difference(_acceptedAt!).inSeconds <= 5;
    transport = feedState != 'Connected' && recentRead
        ? 'Connected · polling'
        : feedState;
    if (transport != 'Connected') current = false;
    notifyListeners();
  }

  void _closeFeed() {
    _feed?.connection.removeListener(_transportChanged);
    unawaited(_events?.cancel());
    _feed?.close();
    _feed = null;
  }

  bool _valid(int generation) =>
      !_disposed && active && generation == _generation;
  Future<void> refresh({bool force = false}) async {
    if (!active || ids.isEmpty || (loading && !force)) return;
    final generation = ++_generation;
    loading = true;
    current = false;
    notifyListeners();
    try {
      final result = await api.request(
        'GET',
        '/live/snapshot?session_ids=${ids.join(',')}',
      );
      if (!_valid(generation)) return;
      final asOf = DateTime.parse(result['as_of'] as String);
      final clockOffset = asOf.difference(now().toUtc());
      final nextCharts = <String, Json>{};
      final failures = <String, String>{};
      final available = (result['items'] as List)
          .cast<Json>()
          .where((item) => item['latest'] != null)
          .map((item) => item['metadata']['session']['session_id'] as String)
          .toSet();
      final requested =
          chartRequests ??
          [
            {'metric': metric, 'minutes': windowMinutes, 'ids': ids},
          ];
      for (final chart in requested) {
        for (final id in (chart['ids'] as List).cast<String>().where(
          available.contains,
        )) {
          final key = chartRequests == null
              ? id
              : chartKey(
                  id,
                  chart['metric'] as String,
                  chart['minutes'] as int,
                );
          if (nextCharts.containsKey(key) || failures.containsKey(key)) {
            continue;
          }
          final from = asOf
              .subtract(Duration(minutes: chart['minutes'] as int))
              .toIso8601String();
          try {
            nextCharts[key] = await api.request(
              'GET',
              '/sessions/$id/series?${Uri(queryParameters: {'metric': chart['metric'] as String, 'from': from, 'to': asOf.toIso8601String()}).query}',
            );
            if (!_valid(generation)) return;
          } on ApiException catch (failure) {
            if ([401, 403, 404].contains(failure.status)) rethrow;
            failures[key] = failure.message;
          }
        }
      }
      if (!_valid(generation)) return;
      snapshot = result;
      charts = nextCharts;
      chartErrors = failures;
      _acceptedAt = now().toUtc();
      _clockOffset = clockOffset;
      error = null;
      current = failures.isEmpty;
      transport = _feed?.connection.value == 'Connected'
          ? 'Connected'
          : 'Connected · polling';
    } on ApiException catch (failure) {
      if (!_valid(generation)) return;
      error = failure.message;
      if ([401, 403, 404].contains(failure.status)) {
        _clearPrivate();
        final allowed = <String>[];
        if (failure.status != 401) {
          for (final id in ids) {
            try {
              await api.request('GET', '/sessions/$id');
              allowed.add(id);
            } on ApiException catch (check) {
              if (![403, 404].contains(check.status)) {
                error = check.message;
                transport = 'Offline';
                return;
              }
            }
          }
        }
        if (!_valid(generation)) return;
        if (!listEquals(allowed, ids)) {
          ids = allowed;
          notice = 'Unavailable sessions were removed from this view.';
          _openFeed();
          if (ids.isNotEmpty) unawaited(refresh(force: true));
        } else {
          // The role may have changed while metadata remains readable.
          ids = [];
          _closeFeed();
        }
      } else {
        transport = 'Offline';
      }
    } catch (_) {
      if (_valid(generation)) {
        error = 'Unable to refresh this view. Retry when connected.';
        transport = 'Offline';
      }
    } finally {
      if (_valid(generation)) {
        loading = false;
        notifyListeners();
      }
    }
  }

  void freeze() {
    if (snapshot == null || frozen) return;
    frozenSnapshot = copyJson(snapshot!);
    frozenCharts = {
      for (final entry in charts.entries) entry.key: copyJson(entry.value),
    };
    notifyListeners();
  }

  Future<void> resume() async {
    await refresh(force: true);
    if (_disposed || error != null || snapshot == null) return;
    frozenSnapshot = null;
    frozenCharts = {};
    notifyListeners();
  }

  Future<void> configure({int? minutes, String? chartMetric}) async {
    if (minutes != null) windowMinutes = minutes;
    if (chartMetric != null) metric = chartMetric;
    frozenSnapshot = null;
    frozenCharts = {};
    charts = {};
    await refresh(force: true);
  }

  void _clearPrivate() {
    snapshot = null;
    frozenSnapshot = null;
    charts = {};
    frozenCharts = {};
    chartErrors = {};
    _acceptedAt = null;
  }

  void stop() {
    active = false;
    _generation++;
    _closeFeed();
    _poll?.cancel();
    _age?.cancel();
    loading = false;
    current = false;
    _clearPrivate();
  }

  @override
  void dispose() {
    stop();
    _disposed = true;
    super.dispose();
  }
}
