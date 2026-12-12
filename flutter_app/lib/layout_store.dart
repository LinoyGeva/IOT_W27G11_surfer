import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';

import 'api.dart';
import 'layout_model.dart';
import 'preferences.dart';

class LayoutStore extends ChangeNotifier {
  LayoutStore(this.api, this.context, this.preferences);
  final DashboardApi api;
  final String context;
  final PreferencesStore preferences;
  Json? saved, draft;
  bool loading = true, saving = false, conflict = false, _disposed = false;
  String? error, notice;
  Timer? _undoTimer;
  Json? _removed;
  Map<String, Json> _removedCells = {};
  int _removedIndex = 0;
  bool get editing => draft != null;
  bool get dirty =>
      draft != null && jsonEncode(draft) != jsonEncode(saved!['document']);
  bool get canUndo => _removed != null;
  Json get document => draft ?? saved!['document'] as Json;
  Json get catalog => saved!['catalog'] as Json;
  int _generation = 0;
  void changed() {
    if (!_disposed) notifyListeners();
  }

  Future<void> load() async {
    final generation = ++_generation;
    loading = true;
    error = null;
    changed();
    try {
      final result = await api.request('GET', '/layouts/$context');
      if (_disposed || generation != _generation) return;
      saved = copyJson(result);
      draft = null;
      conflict = false;
    } catch (failure) {
      if (!_disposed && generation == _generation) error = failure.toString();
    } finally {
      if (!_disposed && generation == _generation) {
        loading = false;
        changed();
      }
    }
  }

  void begin() {
    if (saved == null) return;
    draft = copyJson(saved!['document'] as Json);
    notice = null;
    error = null;
    changed();
  }

  void cancel() {
    draft = null;
    error = null;
    conflict = false;
    _clearUndo();
    changed();
  }

  void reset() {
    draft = copyJson(saved!['defaults'] as Json);
    _clearUndo();
    changed();
  }

  Future<void> save({int? expected}) async {
    if (draft == null || saving) return;
    saving = true;
    error = null;
    changed();
    final document = copyJson(draft!);
    try {
      final result = await api.request('PUT', '/layouts/$context', {
        'expected_revision': expected ?? saved!['revision'],
        'document': document,
      });
      if (_disposed) return;
      saved = copyJson(result);
      draft = null;
      conflict = false;
      notice = 'Layout saved.';
      _clearUndo();
    } on ApiException catch (failure) {
      if (!_disposed) {
        error = failure.message;
        conflict = failure.status == 409;
      }
    } finally {
      if (!_disposed) {
        saving = false;
        changed();
      }
    }
  }

  void configure(String id, Json settings) {
    if (saving) return;
    final widget = (draft!['widgets'] as List).cast<Json>().firstWhere(
      (w) => w['widget_id'] == id,
    );
    widget['settings'] = copyJson(settings);
    changed();
  }

  bool move(String id, String size, Json changes) {
    final cells = arrangement(document, catalog, size),
        columns = catalog['breakpoints'][size]['columns'] as int;
    final old = cells.firstWhere((c) => c['widget_id'] == id),
        next = {...old, ...changes};
    if (saving) return false;
    if (['x', 'y', 'w', 'h'].every((field) => old[field] == next[field])) {
      return true;
    }
    final widget = (document['widgets'] as List).cast<Json>().firstWhere(
      (w) => w['widget_id'] == id,
    );
    final type = catalog['types'][widget['type']];
    if (next['w'] < type['min_w'] ||
        next['h'] < type['min_h'] ||
        next['h'] > catalog['max_height']) {
      return false;
    }
    final result = place(cells, next, columns, catalog['max_rows'] as int);
    if (result == null) {
      error = 'This placement does not fit. The last valid position was kept.';
      changed();
      return false;
    }
    draft!['arrangements'][size] = result;
    error = null;
    changed();
    return true;
  }

  void add(String type, String size, {Json? duplicate}) {
    if (saving) return;
    if ((document['widgets'] as List).length >= catalog['max_widgets']) {
      error = 'A screen can contain up to ${catalog['max_widgets']} widgets.';
      changed();
      return;
    }
    final widget = duplicate == null
        ? newWidget(type, catalog, preferences)
        : {...copyJson(duplicate), 'widget_id': widgetId()};
    final next = copyJson(document),
        arrangements = next['arrangements'] as Json;
    final sizes = {...arrangements.keys, size};
    for (final name in sizes) {
      final cells = arrangement(document, catalog, name),
          columns = catalog['breakpoints'][name]['columns'] as int;
      final definition = catalog['types'][type];
      final original = duplicate == null
          ? null
          : cells
                .where((c) => c['widget_id'] == duplicate['widget_id'])
                .firstOrNull;
      final bottom = cells.fold<int>(
        0,
        (max, c) => max > c['y'] + c['h'] ? max : c['y'] + c['h'],
      );
      final cell = {
        'widget_id': widget['widget_id'],
        'x': original?['x'] ?? 0,
        'y': original == null ? bottom : original['y'] + original['h'],
        'w':
            original?['w'] ??
            (definition['default_w'] as int).clamp(1, columns),
        'h': original?['h'] ?? definition['default_h'],
      };
      final placed = place(cells, cell, columns, catalog['max_rows'] as int);
      if (placed == null) {
        error = 'There is no room for another widget in this arrangement.';
        changed();
        return;
      }
      arrangements[name] = placed;
    }
    (next['widgets'] as List).add(widget);
    draft = next;
    error = null;
    changed();
  }

  void remove(String id) {
    if (saving) return;
    _clearUndo();
    final widgets = draft!['widgets'] as List;
    _removedIndex = widgets.indexWhere((w) => w['widget_id'] == id);
    _removed = copyJson(widgets[_removedIndex] as Json);
    final grids = draft!['arrangements'] as Json;
    for (final name in grids.keys) {
      final cells = (grids[name] as List).cast<Json>();
      _removedCells[name] = copyJson(
        cells.firstWhere((c) => c['widget_id'] == id),
      );
      cells.removeWhere((c) => c['widget_id'] == id);
      grids[name] = cells;
    }
    widgets.removeAt(_removedIndex);
    _undoTimer = Timer(const Duration(seconds: 5), () {
      _clearUndo();
      changed();
    });
    changed();
  }

  void undo() {
    if (saving) return;
    if (_removed == null) return;
    final next = copyJson(document), widgets = next['widgets'] as List;
    if (widgets.length >= catalog['max_widgets']) return;
    final grids = next['arrangements'] as Json;
    for (final name in grids.keys) {
      final cells = (grids[name] as List).cast<Json>(),
          columns = catalog['breakpoints'][name]['columns'] as int;
      final type = catalog['types'][_removed!['type']];
      final bottom = cells.fold<int>(
        0,
        (height, c) => height > c['y'] + c['h'] ? height : c['y'] + c['h'],
      );
      final old =
          _removedCells[name] ??
          {
            'widget_id': _removed!['widget_id'],
            'x': 0,
            'y': bottom,
            'w': (type['default_w'] as int).clamp(1, columns),
            'h': type['default_h'],
          };
      final placed = place(cells, old, columns, catalog['max_rows'] as int);
      if (placed == null) {
        error = 'Undo does not fit the current grid. Make room and retry.';
        changed();
        return;
      }
      grids[name] = placed;
    }
    widgets.insert(_removedIndex.clamp(0, widgets.length), _removed);
    draft = next;
    _clearUndo();
    changed();
  }

  void _clearUndo() {
    _undoTimer?.cancel();
    _removed = null;
    _removedCells = {};
  }

  @override
  void dispose() {
    _disposed = true;
    _generation++;
    _clearUndo();
    super.dispose();
  }
}
