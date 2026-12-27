import 'package:material_ui/material_ui.dart';

import 'device_setup_platform.dart';
import 'device_setup_store.dart';
import 'device_setup_transport.dart';
import 'device_equipment.dart';
import 'device_wifi.dart';

class DeviceSetupPage extends StatefulWidget {
  const DeviceSetupPage({
    super.key,
    required this.verified,
    required this.active,
    this.transport,
  });
  final bool verified, active;
  final DeviceSetupTransport? transport;
  @override
  State<DeviceSetupPage> createState() => _DeviceSetupPageState();
}

class _DeviceSetupPageState extends State<DeviceSetupPage> {
  late final DeviceSetupStore store;
  @override
  void initState() {
    super.initState();
    store = DeviceSetupStore(widget.transport ?? createDeviceSetupTransport())
      ..addListener(_changed);
    store.polling = widget.active;
  }

  @override
  void didUpdateWidget(covariant DeviceSetupPage oldWidget) {
    super.didUpdateWidget(oldWidget);
    store.polling = widget.active;
  }

  void _changed() {
    if (mounted) setState(() {});
  }

  @override
  void dispose() {
    store.removeListener(_changed);
    store.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) {
    final enabled = widget.verified && store.transport.supported && !store.busy;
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
                store.supportsEquipment
                    ? 'Choose the equipment connected by the Pi. The Pi’s recording account stays unchanged.'
                    : 'This step checks connectivity and configures optional Pi Wi-Fi. It does not change the Pi’s recording account.',
              ),
              if (!widget.verified)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 12),
                  child: Text(
                    'Verify your surfer email before connecting a device.',
                  ),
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
                  onPressed: enabled ? store.connect : null,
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
                    onPressed: enabled ? store.authorize : null,
                    child: Text(
                      store.supportsEquipment
                          ? 'Authorize device setup'
                          : 'Authorize Wi-Fi controls',
                    ),
                  ),
                ],
                if (store.authorized) ...[
                  if (store.supportsEquipment)
                    DeviceEquipment(store: store, wifi: wifi)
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
