import 'device_setup_transport.dart';

// Text is selected locally by allowlisted code, never from raw producer messages.
const diagnosticMessages = <String, String>{
  'WIFI_OFF': 'Pi Wi-Fi is off. Bluetooth setup still works; live uploads are unavailable.',
  'WIFI_DISCONNECTED':
      'Pi Wi-Fi is not connected. Choose a network or continue offline.',
  'INTERNET_UNAVAILABLE':
      'Pi Wi-Fi is connected, but internet access is unavailable.',
  'WIFI_STATUS_UNKNOWN': 'Pi Wi-Fi status cannot be confirmed.',
  'PERMISSION_REQUIRED': 'Required permissions must be granted on the Pi.',
  'LOCATION_REQUIRED': 'Enable Android location services for Wi-Fi scanning.',
  'MANAGED_DEVICE_REQUIRED':
      'This Pi needs management permission to configure Wi-Fi.',
  'NO_CONNECTED_DEVICE':
      'No equipment is connected. Connect at least one device to finish setup.',
  'GLASSES_NOT_CONNECTED':
      'Selected glasses are not connected. Check power and range.',
  'ATLAS_NOT_CONNECTED':
      'Selected Atlas is not connected. Check power and range.',
  'HR_NOT_CONNECTED':
      'Selected HR band is not connected. Check power and range.',
  'TIME_UNVERIFIED': 'Recording time is unverified. Connect Pi Wi-Fi to calibrate its recording clock.',
  'RECORDING_ERROR': 'Recording failed. Check controller setup and local storage before retrying.',
  'STORAGE_LOW': 'Pi storage is low. Recording may be unavailable; pending data has not been discarded.',
  'UPLOAD_BLOCKED':
      'Some pending uploads need attention. Earlier recordings remain stored.',
  'UPLOAD_PENDING':
      'Recordings are waiting to upload when the backend is available.',
  'CONFIGURATION_PENDING':
      'Finish or cancel the equipment changes before recording.',
  'HEALTH_UNAVAILABLE':
      'Controller health could not be read. Reconnect and retry.',
  'CONDITION_CLEARED': 'A previous controller condition has cleared. Check Current status below.',
  'WIFI_SCANNING': 'Scanning for Wi-Fi networks.',
  'WIFI_CONNECTING': 'Connecting to the selected Wi-Fi network.',
  'WIFI_SCAN_COMPLETE': 'Wi-Fi scan completed.',
  'WIFI_CONNECTED': 'Pi joined the selected Wi-Fi network.',
  'EQUIPMENT_SCANNING': 'Scanning for equipment.',
  'EQUIPMENT_CONNECTING': 'Connecting to the selected equipment.',
  'EQUIPMENT_READY': 'Equipment operation completed.',
  'EQUIPMENT_SAVED': 'Equipment setup saved.',
  'ACCOUNT_PREPARING': 'Preparing the protected surfer connection.',
  'ACCOUNT_PREPARED': 'Controller ready to verify the surfer connection.',
  'ACCOUNT_CONNECTING': 'Verifying the surfer connection.',
  'ACCOUNT_CONNECTED': 'Surfer connection accepted by the controller.',
  'UNAUTHORIZED': 'Authorize the protected Bluetooth connection first.',
  'INVALID_REQUEST': 'The controller could not accept this setup request. Check the selection and retry.',
  'UNSUPPORTED_VERSION':
      'Update the controller and dashboard to compatible versions.',
  'ID_CONFLICT': 'This setup request changed. Reconnect and retry.',
  'BUSY': 'A setup operation is already running. Wait for it to finish.',
  'REQUEST_LIMIT': 'Reconnect to begin a new setup attempt.',
  'CLOSED': 'The Bluetooth setup session ended. Reconnect.',
  'CANCELLED': 'Setup operation cancelled.',
  'SCAN_FAILED': 'The scan failed. Check permissions and retry.',
  'SCAN_THROTTLED': 'Android delayed the scan. Wait briefly before retrying.',
  'CONNECT_FAILED':
      'Connection failed. Check the selected device or network and retry.',
  'CONNECT_TIMEOUT':
      'The connection timed out. Check power, range and network credentials.',
  'SAVED_NETWORK_EXISTS':
      'This network is saved already. Choose its saved entry.',
  'UNSUPPORTED_SECURITY': 'This network security type is not supported.',
  'SESSION_OPEN': 'End the current session before changing equipment.',
  'DEVICE_NOT_FOUND':
      'Scan again and select equipment from the latest results.',
  'SOURCE_IN_USE': 'That device is assigned to another sensor role.',
  'BLUETOOTH_OFF': 'Bluetooth is off on the Pi. Enable it before reconnecting.',
  'LIVE_MODE_REQUIRED': 'Turn off Mock data before configuring live equipment.',
  'CONFIGURATION_CHANGED':
      'Connections changed during review. Review and finish again.',
  'SAVED_NETWORK_NOT_FOUND': 'That network is no longer saved on the Pi.',
  'AMBIGUOUS_NETWORK':
      'Multiple saved network profiles need attention on the Pi.',
  'DEVICE_SETUP_UNAVAILABLE':
      'Update the controller to support surfer assignment.',
  'INVALID_GRANT': 'The controller could not verify the account connection. Reconnect and retry.',
  'LOGIN_EXPIRED': 'The account connection expired. Reconnect and retry.',
  'SESSION_CONFIRMATION_REQUIRED':
      'Confirm ending the previous session before switching surfer.',
  'DISCONNECTED':
      'The phone lost its Bluetooth connection. Reconnect to check the Pi.',
  'TIMEOUT':
      'The phone did not receive a Bluetooth response. Reconnect and retry.',
  'CONNECTION_FAILED': 'The phone could not complete the Bluetooth connection.',
  'UNSUPPORTED_BROWSER': 'Open the dashboard over HTTPS in Android Chrome.',
  'SURFER_NOT_AUTHORIZED':
      'Your access to this surfer changed. Refresh your groups.',
  'VERIFIED_SURFER_REQUIRED': 'Choose a verified surfer account.',
  'SURFER_REQUIRED': 'Choose a surfer account you are authorized to connect.',
  'DEVICE_REVOKED':
      'The controller authorization was revoked. Contact an administrator.',
  'EMAIL_UNVERIFIED': 'Verify your dashboard email before account assignment.',
  'HANDOFF_CHANGED': 'The account connection changed. Reconnect and retry.',
  'HANDOFF_CONFLICT': 'The account connection changed. Reconnect and retry.',
};
String diagnosticMessage(String code) =>
    diagnosticMessages[code] ??
    'Device setup reported an issue. Retry or reconnect.';
String safeDiagnosticCode(Object? code) =>
    code is String && diagnosticMessages.containsKey(code)
    ? code
    : 'UNKNOWN_DIAGNOSTIC';
const diagnosticComponents = {
  'HUB',
  'STORAGE',
  'CLOUD_UPLOAD',
  'MAVERICK',
  'VAKAROS_ATLAS',
  'GARMIN_HRM',
};

class SetupDiagnosticEvent {
  SetupDiagnosticEvent(
    this.id,
    this.sequence,
    this.atMs,
    this.code,
    this.level,
    this.component,
    this.source,
  );
  final String id, code, level, component, source;
  final int sequence, atMs;
  String get message => diagnosticMessage(code);
}

class SetupDiagnosticState {
  String? scope, error;
  int latest = 0, nowMs = 0;
  bool truncated = false;
  List<Map<String, dynamic>> health = [];
  final List<SetupDiagnosticEvent> events = [];
  final List<SetupDiagnosticEvent> local = [];
  void clear() {
    scope = null;
    error = null;
    latest = 0;
    nowMs = 0;
    truncated = false;
    health = [];
    events.clear();
    local.clear();
  }

  void phoneFailure(String code, {bool backend = false}) {
    final safe = safeDiagnosticCode(code);
    if (local.isNotEmpty && local.last.code == safe) {
      return;
    }
    local.add(
      SetupDiagnosticEvent(
        'phone-${local.length}',
        0,
        0,
        safe,
        'WARN',
        'HUB',
        backend ? 'Account service via phone' : 'Phone Bluetooth',
      ),
    );
    if (local.length > 10) {
      local.removeAt(0);
    }
  }

  int? apply(Map<String, dynamic> reply) {
    Never invalid() => throw const DeviceSetupException('INVALID_REPLY');
    int number(Object? value, [int max = 1000000000000000]) =>
        value is int && value >= 0 && value <= max ? value : invalid();
    String uuid(Object? value) =>
        value is String &&
            RegExp(
              r'^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$',
            ).hasMatch(value)
        ? value
        : invalid();
    String level(Object? value) =>
        const {'INFO', 'WARN', 'ERROR'}.contains(value)
        ? value as String
        : invalid();
    String component(Object? value) =>
        diagnosticComponents.contains(value) ? value as String : invalid();
    if (reply['version'] != 1 ||
        reply['diagnostics'] is! Map<String, dynamic>) {
      invalid();
    }
    final data = reply['diagnostics'] as Map<String, dynamic>;
    final nextScope = uuid(data['scope_id']), now = number(data['now_ms']);
    final sequence = number(data['latest_sequence'], 1000000000);
    if (data['items'] is! List ||
        data['health'] is! List ||
        data['truncated'] is! bool) {
      invalid();
    }
    final items = data['items'] as List, issues = data['health'] as List;
    if (items.length > 50 || issues.length > 12) invalid();
    final fresh = <SetupDiagnosticEvent>[];
    for (final raw in items) {
      if (raw is! Map<String, dynamic>) invalid();
      final at = number(raw['at_ms']),
          seq = number(raw['sequence'], 1000000000);
      if (at > now || seq < 1 || seq > sequence) invalid();
      fresh.add(
        SetupDiagnosticEvent(
          uuid(raw['event_id']),
          seq,
          at,
          safeDiagnosticCode(raw['code']),
          level(raw['level']),
          component(raw['component']),
          'Pi via Bluetooth',
        ),
      );
    }
    final current = <Map<String, dynamic>>[];
    for (final raw in issues) {
      if (raw is! Map<String, dynamic>) invalid();
      current.add({
        'code': safeDiagnosticCode(raw['code']),
        'level': level(raw['level']),
        'component': component(raw['component']),
        if (raw['count'] != null) 'count': number(raw['count'], 1000000000),
      });
    }
    final next = data['next_after'] == null
        ? null
        : number(data['next_after'], 1000000000);
    if (next != null && (fresh.isEmpty || next != fresh.last.sequence)) {
      invalid();
    }
    if (scope != nextScope) {
      events.clear();
      latest = 0;
      truncated = false;
      if (scope != null) local.clear();
    }
    scope = nextScope;
    nowMs = now;
    health = current;
    error = null;
    truncated = truncated || data['truncated'] == true;
    final merged = {
      for (final e in events) e.id: e,
      for (final e in fresh) e.id: e,
    };
    events
      ..clear()
      ..addAll(
        merged.values.toList()
          ..sort((a, b) => a.sequence.compareTo(b.sequence)),
      );
    while (events.length > 50) {
      events.removeAt(0);
    }
    latest = events.isEmpty ? sequence : events.last.sequence;
    return next;
  }
}
