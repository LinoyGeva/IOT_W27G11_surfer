import 'dart:async';
import 'dart:convert';
import 'dart:math';

import 'package:flutter/foundation.dart';

import 'device_setup_transport.dart';

class DeviceSetupStore extends ChangeNotifier {
  DeviceSetupStore(this.transport) {
    transport.onDisconnect = () => disconnect(reason: 'DISCONNECTED');
  }
  final DeviceSetupTransport transport;
  Map<String, dynamic>? info, status, equipment, wifiLink;
  String? error;
  bool busy = false, authorized = false;
  bool polling = true;
  int _generation = 0;
  Timer? _poll;
  bool _disposed = false;
  bool _refreshing = false;
  bool get connected => info != null;
  bool get pairingEnabled =>
      info?['controls'] == 'ANDROID_AUTHENTICATED_PAIRING';
  bool get wifiWorking =>
      status?['state'] == 'SCANNING' || status?['state'] == 'CONNECTING';
  bool get working =>
      wifiWorking ||
      equipment?['state'] == 'SCANNING' ||
      equipment?['state'] == 'CONNECTING';
  bool get supportsEquipment => info?['equipment_supported'] == true;
  List<Map<String, dynamic>> get sources =>
      (equipment?['sources'] as List? ?? const []).cast<Map<String, dynamic>>();
  List<Map<String, dynamic>> get candidates =>
      (equipment?['candidates'] as List? ?? const [])
          .cast<Map<String, dynamic>>();
  List<Map<String, dynamic>> get networks =>
      (status?['networks'] as List? ?? const [])
          .whereType<Map<String, dynamic>>()
          .toList();

  Future<void> _run(Future<void> Function(int generation) action) async {
    if (_disposed || busy) return;
    final generation = _generation;
    busy = true;
    error = null;
    notifyListeners();
    try {
      await action(generation);
    } catch (failure) {
      if (generation == _generation && !_disposed) {
        error = _safeError(
          failure is DeviceSetupException ? failure.code : null,
        );
        if (error == 'DISCONNECTED' || error == 'TIMEOUT') {
          disconnect(reason: error);
        }
      }
    } finally {
      if (generation == _generation && !_disposed) {
        busy = false;
        notifyListeners();
      }
    }
  }

  void _apply(Map<String, dynamic> reply) {
    if (reply['version'] != 1) {
      throw const DeviceSetupException('INVALID_REPLY');
    }
    if (reply['status'] case final Map<String, dynamic> snapshot) {
      final networks = snapshot['networks'];
      final connection = snapshot['connection'];
      if (snapshot['version'] != 1 ||
          !const {
            'UNCONFIGURED',
            'SCANNING',
            'SCAN_COMPLETE',
            'CONNECTING',
            'CONNECTED',
            'ERROR',
            'CLOSED',
          }.contains(snapshot['state']) ||
          networks is! List ||
          networks.length > 32 ||
          networks.any(
            (row) =>
                row is! Map<String, dynamic> ||
                !_ssid(row['ssid']) ||
                !const {
                  'wpa2',
                  'wpa3',
                  'unsupported',
                }.contains(row['security']) ||
                row['rssi'] is! int ||
                row.containsKey('saved') && row['saved'] is! bool,
          ) ||
          connection != null &&
              (connection is! Map<String, dynamic> ||
                  connection['ssid'] is! String ||
                  connection['internet_available'] is! bool)) {
        throw const DeviceSetupException('INVALID_REPLY');
      }
      status = snapshot;
    } else if (reply['error'] == null) {
      throw const DeviceSetupException('INVALID_REPLY');
    }
    final gear = reply['equipment'];
    if (supportsEquipment && gear == null) {
      throw const DeviceSetupException('INVALID_REPLY');
    }
    if (gear != null) {
      if (gear is! Map<String, dynamic> || !_validEquipment(gear)) {
        throw const DeviceSetupException('INVALID_REPLY');
      }
      equipment = gear;
    }
    final capabilities = reply['capabilities'];
    if (capabilities != null) {
      if (capabilities is! Map<String, dynamic> ||
          capabilities['scan_available'] is! bool ||
          capabilities['configure_available'] is! bool ||
          capabilities['wifi_reason'] != null &&
              capabilities['wifi_reason'] is! String) {
        throw const DeviceSetupException('INVALID_REPLY');
      }
      info = {
        ...?info,
        for (final key in [
          'scan_available',
          'configure_available',
          'wifi_reason',
        ])
          key: capabilities[key],
      };
    }
    final link = reply['wifi_link'];
    if (link != null) {
      if (link is! Map<String, dynamic> ||
          !const {
            'UNKNOWN',
            'OFF',
            'DISCONNECTED',
            'CONNECTED',
          }.contains(link['state']) ||
          link['ssid'] != null && !_ssid(link['ssid']) ||
          link['internet_available'] is! bool ||
          link['state'] != 'CONNECTED' &&
              (link['ssid'] != null || link['internet_available'] == true)) {
        throw const DeviceSetupException('INVALID_REPLY');
      }
      wifiLink = link;
    }
    final code = reply['error'] ?? equipment?['error'] ?? status?['error'];
    error = code == null ? null : _safeError(code is String ? code : null);
  }

  Future<void> connect() => _run((generation) async {
    final value = await transport.connect();
    if (generation != _generation) return;
    if (value['version'] != 1 ||
        value['wire_version'] != 1 ||
        value['scan_available'] is! bool ||
        value['configure_available'] is! bool ||
        value['wifi_reason'] != null && value['wifi_reason'] is! String ||
        !const {
          'READ_ONLY',
          'ANDROID_AUTHENTICATED_PAIRING',
        }.contains(value['controls'])) {
      transport.disconnect();
      throw const DeviceSetupException('UNSUPPORTED_VERSION');
    }
    info = value;
  });
  Future<void> authorize() => _run((generation) async {
    if (!pairingEnabled) throw const DeviceSetupException('UNAUTHORIZED');
    final reply = await transport.authorize();
    if (generation != _generation) return;
    _apply(reply);
    if (reply['error'] != null) return;
    authorized = true;
    _poll?.cancel();
    _poll = Timer.periodic(const Duration(seconds: 2), (_) {
      if (!busy && authorized && polling) unawaited(refresh());
    });
  });
  Future<void> refresh() async {
    if (_disposed || busy || _refreshing || !authorized) return;
    final generation = _generation;
    _refreshing = true;
    try {
      final reply = await transport.refresh();
      if (generation == _generation && !_disposed && !busy) {
        _apply(reply);
        notifyListeners();
      }
    } catch (failure) {
      if (generation == _generation && !_disposed) {
        error = _safeError(
          failure is DeviceSetupException ? failure.code : null,
        );
        if (error == 'DISCONNECTED' || error == 'TIMEOUT') {
          disconnect(reason: error);
        } else {
          notifyListeners();
        }
      }
    } finally {
      if (generation == _generation) _refreshing = false;
    }
  }

  Future<void> command(String op, [Map<String, dynamic> fields = const {}]) =>
      _run((generation) async {
        if (!authorized) throw const DeviceSetupException('UNAUTHORIZED');
        final reply = await transport.send({
          'version': 1,
          'request_id': _uuid(),
          'op': op,
          ...fields,
        });
        if (generation == _generation) _apply(reply);
      });
  void disconnect({String? reason}) {
    _generation++;
    _poll?.cancel();
    _poll = null;
    transport.disconnect();
    info = null;
    status = null;
    equipment = null;
    wifiLink = null;
    authorized = false;
    busy = false;
    _refreshing = false;
    error = reason;
    if (!_disposed) notifyListeners();
  }

  @override
  void dispose() {
    _disposed = true;
    transport.onDisconnect = null;
    disconnect();
    super.dispose();
  }

  String _safeError(String? code) =>
      const {
        'UNAUTHORIZED',
        'INVALID_REQUEST',
        'UNSUPPORTED_VERSION',
        'ID_CONFLICT',
        'BUSY',
        'REQUEST_LIMIT',
        'CLOSED',
        'CANCELLED',
        'WIFI_OFF',
        'PERMISSION_REQUIRED',
        'LOCATION_REQUIRED',
        'MANAGED_DEVICE_REQUIRED',
        'SCAN_FAILED',
        'SCAN_THROTTLED',
        'CONNECT_FAILED',
        'CONNECT_TIMEOUT',
        'SAVED_NETWORK_EXISTS',
        'SAVED_NETWORK_NOT_FOUND',
        'AMBIGUOUS_NETWORK',
        'UNSUPPORTED_SECURITY',
        'DISCONNECTED',
        'TIMEOUT',
        'UNSUPPORTED_BROWSER',
        'INVALID_REPLY',
        'CONNECTION_FAILED',
        'SESSION_OPEN',
        'DEVICE_NOT_FOUND',
        'SOURCE_IN_USE',
        'NO_CONNECTED_DEVICE',
        'BLUETOOTH_OFF',
        'LIVE_MODE_REQUIRED',
        'CONFIGURATION_CHANGED',
      }.contains(code)
      ? code!
      : 'CONNECTION_FAILED';
  String _uuid() {
    final random = Random.secure();
    final bytes = List.generate(16, (_) => random.nextInt(256));
    bytes[6] = (bytes[6] & 15) | 64;
    bytes[8] = (bytes[8] & 63) | 128;
    final hex = bytes.map((b) => b.toRadixString(16).padLeft(2, '0')).join();
    return '${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}';
  }

  bool _ssid(Object? value) =>
      value is String &&
      value.isNotEmpty &&
      utf8.encode(value).length <= 32 &&
      value.runes.every((code) => code >= 32 && code != 127);

  bool _validEquipment(Map<String, dynamic> value) {
    const kinds = {'GLASSES', 'ATLAS', 'HR'};
    final sources = value['sources'], candidates = value['candidates'];
    bool address(dynamic v) =>
        v is String && RegExp(r'^(?:[0-9A-F]{2}:){5}[0-9A-F]{2}$').hasMatch(v);
    bool name(dynamic v) =>
        v == null ||
        v is String &&
            utf8.encode(v).length <= 48 &&
            v.runes.every((c) => c >= 32 && c != 127);
    return value['version'] == 1 &&
        (value['surfer_signed_in'] == null ||
            value['surfer_signed_in'] is bool) &&
        (!value.containsKey('configuration_pending') ||
            value['configuration_pending'] is bool) &&
        const {
          'IDLE',
          'SCANNING',
          'CONNECTING',
          'READY',
          'ERROR',
          'SAVED',
        }.contains(value['state']) &&
        value['can_continue'] is bool &&
        value['session_open'] is bool &&
        value['wifi_connected'] is bool &&
        value['review_token'] is String &&
        RegExp(r'^[0-9a-f]{64}$').hasMatch(value['review_token']) &&
        sources is List &&
        sources.length == 3 &&
        sources.every(
          (s) =>
              s is Map<String, dynamic> &&
              kinds.contains(s['kind']) &&
              (s['address'] == null || address(s['address'])) &&
              name(s['name']) &&
              s['connected'] is bool &&
              s['data_available'] is bool &&
              s['status'] is String,
        ) &&
        sources.map((s) => s['kind']).toSet().length == 3 &&
        candidates is List &&
        candidates.length <= 16 &&
        candidates.every(
          (s) =>
              s is Map<String, dynamic> &&
              kinds.contains(s['kind']) &&
              address(s['address']) &&
              s['name'] is String &&
              name(s['name']) &&
              s['rssi'] is int,
        );
  }
}
