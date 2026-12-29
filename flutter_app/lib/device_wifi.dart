import 'dart:convert';

import 'package:material_ui/material_ui.dart';

import 'device_setup_store.dart';

/// Pi-owned Wi-Fi. A network's credentials stay beside its selected scan row.
class DeviceWifi extends StatefulWidget {
  const DeviceWifi({super.key, required this.store, this.errorText});
  final DeviceSetupStore store;
  final String? errorText;
  @override
  State<DeviceWifi> createState() => _DeviceWifiState();
}

class _DeviceWifiState extends State<DeviceWifi> {
  final ssid = TextEditingController(), password = TextEditingController();
  final form = GlobalKey<FormState>();
  Map<String, dynamic>? selected;
  bool choosing = false, manual = false, reveal = false, joining = false;
  String security = 'wpa2';
  DeviceSetupStore get store => widget.store;
  bool get connected =>
      store.wifiLink?['state'] == 'CONNECTED' ||
      store.wifiLink == null && store.equipment?['wifi_connected'] == true;
  bool get saved =>
      !manual &&
      selected?['saved'] == true &&
      store.info?['saved_wifi_supported'] == true;
  bool get controls => !store.busy && !store.working && store.authorized;

  @override
  void didUpdateWidget(covariant DeviceWifi oldWidget) {
    super.didUpdateWidget(oldWidget);
    if (joining &&
        !store.busy &&
        connected &&
        store.status?['state'] == 'CONNECTED' &&
        store.status?['connection']?['ssid'] == ssid.text &&
        !store.wifiWorking) {
      choosing = false;
      manual = false;
      selected = null;
      password.clear();
    }
    if (!store.busy && !store.wifiWorking) joining = false;
  }

  @override
  void dispose() {
    ssid.dispose();
    password.dispose();
    super.dispose();
  }

  void _choose(Map<String, dynamic> network) => setState(() {
    selected = network;
    manual = false;
    ssid.text = network['ssid'] as String;
    security = network['security'] as String;
    password.clear();
    reveal = false;
  });

  Future<void> _connect() async {
    if (form.currentState?.validate() != true) return;
    final secret = password.text;
    password.clear();
    joining = true;
    await store.command(saved ? 'connect_saved_wifi' : 'connect_wifi', {
      'ssid': ssid.text,
      if (!saved) ...{'security': security, 'password': secret},
    });
  }

  @override
  Widget build(BuildContext context) {
    final canScan = controls && store.info?['scan_available'] == true;
    final canConfigure = controls && store.info?['configure_available'] == true;
    final name = store.wifiLink?['ssid'] as String?;
    final internet =
        store.wifiLink?['internet_available'] == true ||
        store.wifiLink == null && store.equipment?['wifi_connected'] == true;
    final state = store.wifiLink?['state'];
    final networks = [...store.networks];
    if (!manual &&
        selected != null &&
        !networks.any(
          (n) =>
              n['ssid'] == selected!['ssid'] &&
              n['security'] == selected!['security'],
        )) {
      networks.insert(0, selected!);
    }
    final color = connected
        ? const Color(0xff237d46)
        : Theme.of(context).colorScheme.onSurfaceVariant;
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Icon(connected ? Icons.wifi : Icons.wifi_off, color: color),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        'Pi Wi-Fi',
                        style: Theme.of(context).textTheme.titleMedium,
                      ),
                      Text(
                        connected
                            ? 'Connected${name == null ? '' : ' · $name'}'
                            : state == 'OFF' ||
                                  store.info?['wifi_reason'] == 'WIFI_OFF'
                            ? 'Wi-Fi is off'
                            : state == 'DISCONNECTED'
                            ? 'Not connected'
                            : 'Connection not confirmed',
                        style: TextStyle(color: color),
                      ),
                    ],
                  ),
                ),
                if (connected) Icon(Icons.check_circle, color: color),
              ],
            ),
            const SizedBox(height: 8),
            Text(
              connected
                  ? internet
                        ? 'Internet available. Live upload also requires a signed-in Pi account.'
                        : 'Joined Wi-Fi. Internet access is not confirmed; recordings remain local until upload is available.'
                  : 'Wi-Fi is optional for recording. Connect now for live upload, or later to upload saved data.',
            ),
            if (store.wifiWorking) ...[
              const SizedBox(height: 12),
              const LinearProgressIndicator(),
              Text(
                store.status?['state'] == 'SCANNING'
                    ? 'Finding nearby networks…'
                    : 'Connecting to ${ssid.text}…',
              ),
              TextButton(
                onPressed: !store.busy ? () => store.command('cancel') : null,
                child: const Text('Cancel Wi-Fi operation'),
              ),
            ],
            if (widget.errorText != null)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 8),
                child: Text(
                  widget.errorText!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error),
                ),
              ),
            if (!choosing)
              Align(
                alignment: Alignment.centerLeft,
                child: OutlinedButton(
                  onPressed: canScan
                      ? () {
                          setState(() => choosing = true);
                          store.command('scan_wifi');
                        }
                      : null,
                  child: Text(
                    connected ? 'Change network' : 'Find Wi-Fi networks',
                  ),
                ),
              ),
            if (choosing) ...[
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: Text(
                      'Nearby networks',
                      style: Theme.of(context).textTheme.titleSmall,
                    ),
                  ),
                  TextButton(
                    onPressed: canScan
                        ? () => store.command('scan_wifi')
                        : null,
                    child: const Text('Refresh'),
                  ),
                  TextButton(
                    onPressed: !store.busy && !store.wifiWorking
                        ? () => setState(() {
                            choosing = false;
                            selected = null;
                            manual = false;
                            password.clear();
                          })
                        : null,
                    child: const Text('Close'),
                  ),
                ],
              ),
              if (store.status?['state'] == 'SCAN_COMPLETE' &&
                  store.networks.isEmpty)
                const Text(
                  'No nearby networks found. Refresh or add a network manually.',
                ),
              for (final network in networks) ...[
                ListTile(
                  contentPadding: EdgeInsets.zero,
                  leading: Icon(
                    network['security'] == 'unsupported'
                        ? Icons.wifi
                        : Icons.wifi_lock,
                  ),
                  title: Text(network['ssid'] as String),
                  subtitle: Text(
                    connected && network['ssid'] == name
                        ? 'Connected'
                        : network['security'] == 'unsupported'
                        ? 'Network type not supported'
                        : '${(network['security'] as String).toUpperCase()}${network['saved'] == true ? ' · saved on Pi' : ''}',
                  ),
                  trailing:
                      selected?['ssid'] == network['ssid'] &&
                          selected?['security'] == network['security'] &&
                          !manual
                      ? const Icon(Icons.expand_less)
                      : const Icon(Icons.chevron_right),
                  enabled:
                      canConfigure &&
                      network['security'] != 'unsupported' &&
                      !(connected && network['ssid'] == name),
                  onTap: () => _choose(network),
                ),
                if (!manual &&
                    selected?['ssid'] == network['ssid'] &&
                    selected?['security'] == network['security'])
                  _credentials(canConfigure),
              ],
              TextButton(
                onPressed: canConfigure
                    ? () => setState(() {
                        manual = true;
                        selected = null;
                        ssid.clear();
                        password.clear();
                        reveal = false;
                      })
                    : null,
                child: const Text('Add network manually'),
              ),
              if (manual) _credentials(canConfigure),
            ],
            if (store.info?['configure_available'] != true)
              Text(switch (store.info?['wifi_reason']) {
                'LOCATION_REQUIRED' =>
                  'Enable location services on the Pi to scan Wi-Fi.',
                'PERMISSION_REQUIRED' =>
                  'Wi-Fi permissions are needed on the Pi.',
                'WIFI_OFF' =>
                  'Wi-Fi is off. Bluetooth setup remains connected.',
                _ =>
                  'Network changes are managed in Pi settings on this device.',
              }),
          ],
        ),
      ),
    );
  }

  Widget _credentials(bool enabled) => Container(
    margin: const EdgeInsets.only(bottom: 12),
    padding: const EdgeInsets.all(12),
    decoration: BoxDecoration(
      color: Theme.of(context).colorScheme.surfaceContainerHighest,
      borderRadius: BorderRadius.circular(12),
    ),
    child: Form(
      key: form,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          if (manual) ...[
            TextFormField(
              controller: ssid,
              enabled: enabled,
              decoration: const InputDecoration(
                labelText: 'Network name (SSID)',
              ),
              validator: (value) =>
                  value == null ||
                      value.isEmpty ||
                      utf8.encode(value).length > 32 ||
                      value.runes.any((c) => c < 32 || c == 127)
                  ? 'Enter a network name of 1–32 bytes.'
                  : null,
            ),
            DropdownButton<String>(
              value: security,
              isExpanded: true,
              items: const [
                DropdownMenuItem(value: 'wpa2', child: Text('WPA2 personal')),
                DropdownMenuItem(value: 'wpa3', child: Text('WPA3 personal')),
              ],
              onChanged: enabled
                  ? (value) => setState(() => security = value!)
                  : null,
            ),
          ],
          if (saved)
            const Text('Use the settings saved on the Pi. No password needed.')
          else
            TextFormField(
              controller: password,
              enabled: enabled,
              obscureText: !reveal,
              enableSuggestions: false,
              autocorrect: false,
              decoration: InputDecoration(
                labelText:
                    'Password for ${manual ? 'this network' : ssid.text}',
                suffixIcon: IconButton(
                  tooltip: reveal ? 'Hide password' : 'Show password',
                  onPressed: () => setState(() => reveal = !reveal),
                  icon: Icon(reveal ? Icons.visibility_off : Icons.visibility),
                ),
              ),
              validator: (value) =>
                  value == null ||
                      value.length < 8 ||
                      value.length > 63 ||
                      value.runes.any((c) => c < 32 || c > 126)
                  ? 'Use 8–63 printable characters.'
                  : null,
              onFieldSubmitted: (_) {
                if (enabled) _connect();
              },
            ),
          const SizedBox(height: 12),
          FilledButton(
            onPressed: enabled ? _connect : null,
            child: Text(
              saved
                  ? 'Connect using saved Wi-Fi'
                  : 'Connect to ${manual ? 'network' : ssid.text}',
            ),
          ),
        ],
      ),
    ),
  );
}
