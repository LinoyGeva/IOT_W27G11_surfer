import 'package:material_ui/material_ui.dart';

import 'device_setup_platform.dart';
import 'device_setup_store.dart';
import 'device_setup_transport.dart';
import 'device_equipment.dart';
import 'device_wifi.dart';
import 'api.dart';
import 'coach_device_surfer.dart';
import 'device_diagnostics_view.dart';

class DeviceSetupPage extends StatefulWidget {
  const DeviceSetupPage({
    super.key,
    required this.verified,
    required this.active,
    this.transport,
    this.store,
    this.api,
    this.me,
    this.onFinished,
  });
  final bool verified, active;
  final DeviceSetupTransport? transport;
  final DeviceSetupStore? store;
  final DashboardApi? api;
  final Json? me;
  final VoidCallback? onFinished;
  @override
  State<DeviceSetupPage> createState() => _DeviceSetupPageState();
}

class _DeviceSetupPageState extends State<DeviceSetupPage> {
  late final DeviceSetupStore store;
  Json? selectedSurfer;
  bool get choosesSurfer =>
      const {'coach', 'admin'}.contains(widget.me?['user']['user_type']);
  bool get admin => widget.me?['user']['user_type'] == 'admin';
  String? get target =>
      (choosesSurfer
              ? (selectedSurfer?['user_id'])
              : (widget.me?['user']['user_id']))
          as String?;
  String get surferName =>
      ((choosesSurfer
              ? (selectedSurfer?['display_name'])
              : (widget.me?['user']['display_name']))
          as String?) ??
      'surfer';
  bool get accountReady =>
      widget.api == null ||
      store.account?['device_authorized'] == true &&
          store.account?['current_user_id'] == target;
  @override
  void initState() {
    super.initState();
    store =
        widget.store ??
        DeviceSetupStore(widget.transport ?? createDeviceSetupTransport());
    store.addListener(_changed);
    if (widget.store == null) store.polling = widget.active;
  }

  @override
  void didUpdateWidget(covariant DeviceSetupPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (choosesSurfer &&
        widget.active &&
        !oldWidget.active &&
        !store.connected) {
      selectedSurfer = null;
    }
    if (widget.store == null) store.polling = widget.active;
  }

  void _changed() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    store.removeListener(_changed);
    if (widget.store == null) store.dispose();
    super.dispose();
  }

  Future<void> _findPi() async {
    await store.connect();
    if (mounted &&
        widget.api != null &&
        store.connected &&
        store.pairingEnabled) {
      await _authorize();
    }
  }

  Future<void> _authorize() async {
    await store.authorize();
    if (mounted && widget.api != null && store.authorized) {
      await _connectSurfer();
    }
  }

  Future<void> _connectSurfer() async {
    final userId = target, api = widget.api;
    if (userId == null || api == null) return;
    final linked = await store.connectSurfer(
      userId,
      request: (path, body) => api.request('POST', path, body),
      confirmHandover: () async =>
          await showDialog<bool>(
            context: context,
            builder: (context) => AlertDialog(
              title: const Text('End the current session and switch surfer?'),
              content: Text(
                'The Pi has an active or paused session for another surfer. Connect $surferName to end and save that session, then assign future sessions to $surferName. Buffered recordings keep their original owner.',
              ),
              actions: [
                TextButton(
                  onPressed: () => Navigator.pop(context, false),
                  child: const Text('Keep current surfer'),
                ),
                FilledButton(
                  onPressed: () => Navigator.pop(context, true),
                  child: Text('Connect $surferName'),
                ),
              ],
            ),
          ) ??
          false,
    );
    if (linked && mounted) store.labelSurfer(userId, surferName);
  }

  void _finished() {
    if (accountReady) widget.onFinished?.call();
  }

  @override
  Widget build(BuildContext context) {
    final enabled =
        widget.verified &&
        store.transport.supported &&
        !store.busy &&
        (widget.api == null || target != null);
    final wifiError = store.status?['error'];
    final wifi = DeviceWifi(
      store: store,
      errorText: wifiError is String ? _error(wifiError) : null,
    );
    return SingleChildScrollView(
      padding: const EdgeInsets.all(20),
      child: Align(
        alignment: Alignment.topCenter,
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 680),
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.stretch,
            children: [
              Text(
                'Connect a device',
                style: Theme.of(context).textTheme.headlineSmall,
              ),
              const SizedBox(height: 12),
              const Text(
                'Connect your phone to the Pi over Bluetooth. The Pi does not need Wi-Fi for this connection.',
              ),
              const SizedBox(height: 8),
              Text(
                widget.api != null
                    ? choosesSurfer
                          ? 'Choose a surfer, then connect the Pi. No second account sign-in is needed.'
                          : 'Your signed-in surfer account connects to the Pi automatically. No second sign-in is needed.'
                    : store.supportsEquipment
                    ? 'Choose the equipment connected by the Pi. The Pi’s recording account stays unchanged.'
                    : 'This step checks connectivity and configures optional Pi Wi-Fi. It does not change the Pi’s recording account.',
              ),
              DeviceDiagnosticsPanel(store: store),
              if (choosesSurfer && widget.api != null)
                CoachDeviceSurfer(
                  allSurfers: admin,
                  api: widget.api!,
                  enabled: !store.busy && !store.working,
                  selected: target,
                  onSelected: (surfer) {
                    setState(() => selectedSurfer = surfer);
                    if (store.authorized) _connectSurfer();
                  },
                ),
              if (!widget.verified)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 12),
                  child: Text('Verify your email before connecting a device.'),
                ),
              if (!store.transport.supported)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 12),
                  child: Text(
                    'Use Chrome on an Android phone and open the dashboard over HTTPS. Bluetooth access is not available in this browser.',
                  ),
                ),
              const SizedBox(height: 16),
              if (!store.connected)
                FilledButton(
                  onPressed: enabled ? _findPi : null,
                  child: const Text('Find Pi'),
                )
              else ...[
                const Text('Phone → Pi: connected over Bluetooth'),
                if (!store.authorized)
                  Text(
                    'Pi Wi-Fi: ${_reason(store.info?['wifi_reason'] as String?)}',
                  ),
                const SizedBox(height: 12),
                if (!store.pairingEnabled)
                  const Text(
                    'Wi-Fi controls are disabled on this Pi. The device administrator must enable them before configuration.',
                  ),
                if (store.pairingEnabled && !store.authorized) ...[
                  Text(
                    store.supportsEquipment
                        ? 'Authorize this phone to manage the Pi’s equipment over Bluetooth. First pairing may require confirmation on the Pi.'
                        : 'Protected Wi-Fi controls require Android Bluetooth pairing. A first connection may need confirmation on the Pi.',
                  ),
                  FilledButton(
                    onPressed: enabled ? _authorize : null,
                    child: Text(
                      store.supportsEquipment
                          ? 'Authorize device setup'
                          : 'Authorize Wi-Fi controls',
                    ),
                  ),
                ],
                if (store.authorized) ...[
                  if (widget.api != null)
                    Card(
                      child: Padding(
                        padding: const EdgeInsets.all(16),
                        child: Column(
                          crossAxisAlignment: CrossAxisAlignment.stretch,
                          children: [
                            Text(
                              accountReady
                                  ? 'Connected for $surferName'
                                  : 'Connect $surferName before finishing setup.',
                            ),
                            if (!accountReady)
                              FilledButton(
                                onPressed: enabled ? _connectSurfer : null,
                                child: Text('Connect $surferName'),
                              ),
                          ],
                        ),
                      ),
                    ),
                  if (store.supportsEquipment)
                    DeviceEquipment(
                      store: store,
                      wifi: wifi,
                      allowChanges: accountReady,
                      onFinished: _finished,
                    )
                  else
                    wifi,
                ],
                const SizedBox(height: 12),
                OutlinedButton(
                  onPressed: () {
                    store.disconnect();
                  },
                  child: const Text('Disconnect phone'),
                ),
              ],
              if (store.busy || store.working)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 12),
                  child: LinearProgressIndicator(),
                ),
              if (store.error != null && store.error != wifiError)
                Padding(
                  padding: const EdgeInsets.symmetric(vertical: 12),
                  child: Text(
                    _error(store.error!),
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
    );
  }

  String _reason(String? code) => switch (code) {
    null => 'Wi-Fi operations available',
    'WIFI_OFF' =>
      store.info?['configure_available'] == true
          ? 'Wi-Fi is off; Bluetooth remains connected. Scan or Connect will turn Wi-Fi on.'
          : 'Wi-Fi is off; Bluetooth remains connected',
    'MANAGED_DEVICE_REQUIRED' => 'Configured on the Pi in this version',
    'PERMISSION_REQUIRED' => 'Wi-Fi permissions need to be granted on the Pi',
    'LOCATION_REQUIRED' =>
      'Android location services are needed for Wi-Fi scanning',
    _ => 'Wi-Fi operations unavailable',
  };
  String _error(String code) => switch (code) {
    'DEVICE_SETUP_UNAVAILABLE' =>
      'Update the Pi app to enable automatic surfer connection.',
    'INVALID_GRANT' || 'DEVICE_PROOF_REQUIRED' =>
      'The Pi could not verify the account connection. Reconnect and retry.',
    'LOGIN_EXPIRED' || 'HANDOFF_CHANGED' || 'HANDOFF_CONFLICT' =>
      'The account connection changed or expired. Reconnect the Pi and retry.',
    'DEVICE_REVOKED' =>
      'This Pi’s authorization has been revoked. Contact your administrator.',
    'SURFER_NOT_AUTHORIZED' => 'Your access to that surfer changed. Refresh your groups and choose an approved surfer.',
    'VERIFIED_SURFER_REQUIRED' || 'SURFER_REQUIRED' =>
      'Choose a verified surfer account that you are allowed to connect.',
    'EMAIL_UNVERIFIED' =>
      'Verify your dashboard email before connecting a device.',
    'CONFIGURATION_PENDING' => 'Finish or cancel the existing equipment changes before switching surfer.',
    'SESSION_CONFIRMATION_REQUIRED' =>
      'Confirm ending the existing session before switching surfer.',
    'SESSION_OPEN' => 'End the current session before changing equipment, including a paused session.',
    'DEVICE_NOT_FOUND' =>
      'Scan on the Pi and select a device from its latest results.',
    'SOURCE_IN_USE' => 'That device is already assigned to another source. Choose the correct sensor.',
    'NO_CONNECTED_DEVICE' => 'Connect at least one device before continuing.',
    'BLUETOOTH_OFF' => 'Bluetooth is off on the Pi. Enable it and reconnect.',
    'LIVE_MODE_REQUIRED' =>
      'Turn off Mock data on the Pi before configuring live equipment.',
    'CONFIGURATION_CHANGED' => 'Connections changed during review. Check the equipment and finish again.',
    'INVALID_REQUEST' => 'Check the network name and password. Personal Wi-Fi passwords must be 8–63 printable characters.',
    'UNAUTHORIZED' =>
      'Authorize the phone’s protected connection before changing Wi-Fi.',
    'MANAGED_DEVICE_REQUIRED' => 'This Pi needs device-administrator permission to change networks. Bluetooth discovery still works.',
    'PERMISSION_REQUIRED' || 'LOCATION_REQUIRED' || 'WIFI_OFF' => _reason(code),
    'SAVED_NETWORK_EXISTS' => 'This network is already saved. Scan and choose its saved entry. To replace its password, use Pi settings.',
    'SAVED_NETWORK_NOT_FOUND' => 'That personal network is no longer saved on the Pi. Scan again or enter its password.',
    'AMBIGUOUS_NETWORK' => 'The Pi has multiple saved profiles for this network. Resolve them in Pi settings before connecting.',
    'SCAN_THROTTLED' => 'Android delayed the scan. Wait briefly and try again.',
    'CONNECT_TIMEOUT' =>
      store.equipment?['error'] == code
          ? 'The Pi could not confirm the selected device. Check its power and range, then retry.'
          : 'The Pi could not confirm the requested network. Check its range and credentials, then retry.',
    'BUSY' => 'A setup operation is already running.',
    'REQUEST_LIMIT' => 'The setup session reached its operation limit. Restart phone setup on the Pi before reconnecting.',
    'CANCELLED' => 'Wi-Fi operation cancelled. Saved recordings are unchanged.',
    'UNSUPPORTED_SECURITY' =>
      'The Pi does not support this Wi-Fi security type.',
    'DISCONNECTED' || 'TIMEOUT' => 'Bluetooth connection was interrupted. Reconnect to read the Pi’s current state.',
    'UNSUPPORTED_VERSION' =>
      'The dashboard and Pi setup versions do not match.',
    'INVALID_REPLY' =>
      'The Pi returned an incompatible response. Reconnect and try again.',
    _ => 'Setup did not complete. Check Bluetooth permissions and Android pairing, then reconnect and retry.',
  };
}
