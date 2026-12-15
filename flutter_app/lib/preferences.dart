import 'dart:convert';

import 'package:flutter/foundation.dart';

import 'api.dart';

Json copyJson(Json value) => jsonDecode(jsonEncode(value)) as Json;

class PreferencesStore extends ChangeNotifier {
  PreferencesStore(this.api);
  final DashboardApi api;
  Json? _response;
  Json? _preview;
  Json get saved => _response!['settings'] as Json;
  Json get options => _response!['options'] as Json;
  String get theme =>
      (_preview ?? _response?['settings'])?['theme'] as String? ?? 'light';
  String get speedUnit =>
      (_preview ?? _response?['settings'])?['speed_unit'] as String? ?? 'kmh';
  void accept(Json response, {bool keepPreview = false}) {
    _response = copyJson(response);
    if (!keepPreview) _preview = null;
    notifyListeners();
  }

  void preview(Json draft) {
    _preview = copyJson(draft);
    notifyListeners();
  }

  void clearPreview() {
    _preview = null;
    notifyListeners();
  }

  void clear() {
    _response = null;
    _preview = null;
    notifyListeners();
  }
}
