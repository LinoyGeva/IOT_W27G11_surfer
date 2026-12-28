import 'dart:async';

import 'package:flutter/foundation.dart';

import 'api.dart';

String sessionId(Json view) => view['session']['session_id'] as String;
String sessionTitle(Json view) =>
    view['session']['display_name'] as String? ??
    '${view['owner']['display_name']} · ${view['session']['started_at']}';

String? sessionTimeNotice(Json session) => switch (session['time_quality']) {
  'device_unverified' => 'Time unverified · timestamps use the Pi clock',
  'unknown' => 'Time verification unavailable for this older session',
  _ => null,
};

/// Selection belongs to the view, independently of its current list filters.
class SessionBrowser extends ChangeNotifier {
  SessionBrowser(this.api, {required this.role, required this.mode})
    : scope = role == 'surfer' ? 'own' : 'authorized';
  final DashboardApi api;
  final String role, mode;
  String scope;
  String? groupId, surferId, from, to, cursor, error, notice;
  bool recent = false, loading = true, paging = false;
  List<Json> groups = [], surfers = [], sessions = [];
  final selected = <String, Json>{};
  Json? detail;
  int _generation = 0;
  int _pages = 1;
  bool _disposed = false;

  String query({bool withSurfer = true}) => Uri(
    queryParameters: {
      'mode': mode,
      'scope': scope,
      'group_id': ?groupId,
      if (withSurfer && surferId != null) 'surfer_id': surferId!,
      'from': ?from,
      'to': ?to,
      if (recent) 'recent': 'true',
    },
  ).query;

  bool _current(int generation) => !_disposed && generation == _generation;
  bool _eligible(Json view) => mode == 'live'
      ? view['capabilities']['can_view_live'] == true
      : view['capabilities']['can_view_history'] == true;

  Future<void> refresh({bool background = false, String? directId}) async {
    if (background && (loading || paging)) return;
    final generation = ++_generation;
    final pages = background ? _pages : 1;
    if (!background) {
      sessions = [];
      cursor = null;
      _pages = 1;
    }
    loading = true;
    error = null;
    notifyListeners();
    try {
      final memberships = await api.list(
        role == 'admin' ? '/session-groups' : '/groups',
      );
      if (!_current(generation)) return;
      groups = role == 'admin'
          ? memberships
          : memberships
                .where(
                  (g) => g['membership']['membership_status'] == 'approved',
                )
                .map((g) => g['group'] as Json)
                .toList();
      groups.sort(
        (a, b) => (a['group_name'] as String).toLowerCase().compareTo(
          (b['group_name'] as String).toLowerCase(),
        ),
      );
      if (!groups.any((g) => g['group_id'] == groupId)) groupId = null;
      final people = await api.list('/surfers?${query(withSurfer: false)}');
      if (!_current(generation)) return;
      surfers = people
        ..sort(
          (a, b) => (a['user']['display_name'] as String)
              .toLowerCase()
              .compareTo((b['user']['display_name'] as String).toLowerCase()),
        );
      if (!people.any((s) => s['user']['user_id'] == surferId)) surferId = null;
      // Revalidate selections outside the active filter. Another shared group
      // can keep access valid after the selected group membership is removed.
      final fresh = <String, Json>{};
      final inspect = {
        ...selected.keys,
        if (detail != null) sessionId(detail!),
        ?directId,
      };
      Json? refreshedDetail;
      for (final id in inspect) {
        try {
          final view = await api.request(
            'GET',
            '/sessions/${Uri.encodeComponent(id)}',
          );
          if (!_current(generation)) return;
          if (!_eligible(view)) continue;
          if (selected.containsKey(id)) fresh[id] = view;
          if (id ==
              (directId ?? (detail == null ? null : sessionId(detail!)))) {
            refreshedDetail = view;
          }
        } on ApiException catch (failure) {
          if (failure.status != 404 && failure.status != 403) rethrow;
        }
      }
      if (!_current(generation)) return;
      final removed = fresh.length < selected.length;
      selected
        ..clear()
        ..addAll(fresh);
      detail = refreshedDetail;
      if (removed) {
        notice = 'A selected session is no longer available in this view.';
      }
      if (directId != null && refreshedDetail == null) {
        notice = 'This session is unavailable.';
      }
      final refreshed = <String, Json>{};
      String? next;
      for (var i = 0; i < pages; i++) {
        final page = await api.request(
          'GET',
          '/sessions?${query()}${next == null ? '' : '&cursor=${Uri.encodeQueryComponent(next)}'}',
        );
        if (!_current(generation)) return;
        for (final view in (page['items'] as List).cast<Json>()) {
          refreshed[sessionId(view)] = view;
        }
        next = page['next_cursor'] as String?;
        if (next == null) break;
      }
      sessions = refreshed.values.toList();
      cursor = next;
    } catch (failure) {
      if (!_current(generation)) return;
      error = failure.toString();
      sessions = [];
      surfers = [];
      selected.clear();
      detail = null;
      cursor = null;
    } finally {
      if (_current(generation)) {
        loading = false;
        paging = false;
        notifyListeners();
      }
    }
  }

  Future<void> more() async {
    if (cursor == null || loading || paging) return;
    final generation = _generation;
    paging = true;
    notifyListeners();
    try {
      final page = await api.request(
        'GET',
        '/sessions?${query()}&cursor=${Uri.encodeQueryComponent(cursor!)}',
      );
      if (!_current(generation)) return;
      final merged = {for (final s in sessions) sessionId(s): s};
      for (final view in (page['items'] as List).cast<Json>()) {
        merged[sessionId(view)] = view;
      }
      sessions = merged.values.toList();
      cursor = page['next_cursor'] as String?;
      _pages++;
      error = null;
    } catch (failure) {
      if (_current(generation)) {
        error = failure.toString();
        sessions = [];
        selected.clear();
        detail = null;
        cursor = null;
      }
    } finally {
      if (_current(generation)) {
        paging = false;
        notifyListeners();
      }
    }
  }

  void toggle(Json view) {
    final id = sessionId(view);
    notice = null;
    if (selected.containsKey(id)) {
      selected.remove(id);
    } else if (selected.values.any(
      (s) => s['owner']['user_id'] == view['owner']['user_id'],
    )) {
      notice = 'Select one session per surfer. Remove their current selection first.';
    } else if (selected.length == 4) {
      notice = 'Select up to four surfers.';
    } else {
      selected[id] = view;
    }
    notifyListeners();
  }

  Future<void> inspect(Json view) async {
    detail = view;
    await refresh();
  }

  @override
  void dispose() {
    _disposed = true;
    _generation++;
    selected.clear();
    detail = null;
    super.dispose();
  }
}
