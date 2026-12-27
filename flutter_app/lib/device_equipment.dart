import 'package:material_ui/material_ui.dart';

import 'device_setup_store.dart';

class DeviceEquipment extends StatefulWidget {
  const DeviceEquipment({
    super.key,
    required this.store,
    this.wifi,
    this.allowChanges = true,
    this.onFinished,
  });
  final DeviceSetupStore store;
  final Widget? wifi;
  final bool allowChanges;
  final VoidCallback? onFinished;
  @override
  State<DeviceEquipment> createState() => _DeviceEquipmentState();
}

class _DeviceEquipmentState extends State<DeviceEquipment> {
  bool reviewing = false;
  DeviceSetupStore get store => widget.store;
  String label(String kind) => switch (kind) {
    'GLASSES' => 'Glasses',
    'ATLAS' => 'Atlas',
    _ => 'HR band',
  };
  String status(Map<String, dynamic> source) => switch (source['status']) {
    'CONNECTED' => 'Connected · display ready',
    'LIVE' => 'Connected · receiving data',
    'WAITING_FOR_DATA' => 'Connected · waiting for data',
    'RETRYING' => 'Connection lost · retrying',
    'CONNECTING' => 'Connecting…',
    'NOT_SELECTED' => 'Not selected',
    _ => 'Disconnected',
  };
  @override
  Widget build(BuildContext context) {
    final gear = store.equipment;
    if (gear == null) return const SizedBox();
    final enabled =
        widget.allowChanges &&
        !store.busy &&
        !store.working &&
        gear['session_open'] == false;
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        const SizedBox(height: 16),
        Text('Equipment', style: Theme.of(context).textTheme.titleLarge),
        const Text(
          'Connect any of these devices, in any order. At least one must be connected to continue.',
        ),
        if (gear['surfer_signed_in'] == false)
          Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Row(
                children: [
                  const Icon(Icons.person_outline),
                  const SizedBox(width: 12),
                  Expanded(
                    child: Text(
                      store.info?['account_supported'] == true
                          ? 'Surfer sign-in required before recording. Connect the selected surfer above.'
                          : 'Surfer sign-in required before recording. Sign in on the Pi for now; connecting this phone does not sign in its dashboard account.',
                    ),
                  ),
                ],
              ),
            ),
          ),
        if (gear['recovery_failed'] == true)
          const Text(
            'The previous setup could not be fully restored. Retry Cancel, or review all connections before saving.',
          ),
        if (gear['session_open'] == true)
          const Text(
            'End the current session before changing equipment. A paused session is still open.',
          ),
        if (gear['configuration_pending'] == true)
          Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Row(
                children: [
                  const Icon(Icons.lock_outline),
                  const SizedBox(width: 12),
                  const Expanded(
                    child: Text(
                      'Setup has unsaved changes. Finish setup below to enable recording, or cancel your equipment changes.',
                    ),
                  ),
                ],
              ),
            ),
          ),
        for (final source in store.sources)
          Card(
            child: Padding(
              padding: const EdgeInsets.all(16),
              child: Column(
                crossAxisAlignment: CrossAxisAlignment.stretch,
                children: [
                  Text(
                    label(source['kind']),
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                  Text(status(source)),
                  if (source['address'] != null)
                    Text(
                      '${source['name'] ?? label(source['kind'])}\n${source['address']}',
                    ),
                  const SizedBox(height: 8),
                  Wrap(
                    spacing: 8,
                    children: [
                      OutlinedButton(
                        onPressed: enabled
                            ? () {
                                setState(() => reviewing = false);
                                store.command('scan_equipment', {
                                  'kind': source['kind'],
                                });
                              }
                            : null,
                        child: Text('Find ${label(source['kind'])}'),
                      ),
                      if (source['address'] != null ||
                          source['connected'] == true)
                        TextButton(
                          onPressed: enabled
                              ? () {
                                  setState(() => reviewing = false);
                                  store.command('remove_equipment', {
                                    'kind': source['kind'],
                                  });
                                }
                              : null,
                          child: const Text('Remove'),
                        ),
                    ],
                  ),
                  if (gear['kind'] == source['kind'] &&
                      gear['state'] == 'SCANNING')
                    const Text('The Pi is scanning nearby Bluetooth devices…'),
                  for (final candidate in store.candidates.where(
                    (c) => c['kind'] == source['kind'],
                  ))
                    ListTile(
                      contentPadding: EdgeInsets.zero,
                      title: Text(
                        candidate['name'],
                        maxLines: 2,
                        overflow: TextOverflow.ellipsis,
                      ),
                      subtitle: Text(candidate['address']),
                      trailing: OutlinedButton(
                        onPressed: enabled
                            ? () => store.command('connect_equipment', {
                                'kind': candidate['kind'],
                                'address': candidate['address'],
                              })
                            : null,
                        child: const Text('Connect'),
                      ),
                    ),
                  if (gear['kind'] == source['kind'] &&
                      gear['state'] == 'READY' &&
                      store.candidates.isEmpty &&
                      source['connected'] == false)
                    const Text(
                      'No matching devices found. Power on the device and try again.',
                    ),
                ],
              ),
            ),
          ),
        if (gear['state'] == 'SAVED')
          const Padding(
            padding: EdgeInsets.symmetric(vertical: 8),
            child: Text('Equipment saved. Recording has not started.'),
          ),
        if (widget.wifi != null) ...[const SizedBox(height: 12), widget.wifi!],
        if (!reviewing)
          FilledButton(
            onPressed: enabled && gear['can_continue'] == true
                ? () => setState(() => reviewing = true)
                : null,
            child: const Text('Continue'),
          ),
        if (reviewing) ...[
          const SizedBox(height: 12),
          Text(
            'Review equipment',
            style: Theme.of(context).textTheme.titleMedium,
          ),
          for (final source in store.sources)
            Text(
              '${label(source['kind'])}: ${source['connected'] == true ? 'connected' : 'not connected'}',
            ),
          Text(
            gear['wifi_connected'] == true ? 'Pi Wi-Fi has internet access.' : 'Pi Wi-Fi is unavailable. You can connect it later to upload.',
          ),
          Text(
            store.info?['configure_available'] == true
                ? 'Recording will belong to the connected surfer.'
                : 'Wi-Fi settings are managed on the Pi for now. The Pi’s signed-in surfer stays unchanged.',
          ),
          FilledButton(
            onPressed: enabled && gear['can_continue'] == true ? _finish : null,
            child: const Text('Finish equipment setup'),
          ),
        ],
        OutlinedButton(
          onPressed: !store.busy && gear['session_open'] == false
              ? () {
                  setState(() => reviewing = false);
                  store.command('cancel_equipment');
                }
              : null,
          child: const Text('Cancel equipment changes'),
        ),
      ],
    );
  }

  Future<void> _finish() async {
    final gear = store.equipment!;
    final token = gear['review_token'];
    final connected = store.sources
        .where((s) => s['connected'] == true)
        .map((s) => s['kind'])
        .toSet();
    final warnings = <String>[];
    if (gear['recovery_failed'] == true) {
      warnings.add(
        'Previous equipment restoration failed. Saving confirms the connections currently shown.',
      );
    }
    if (!connected.contains('GLASSES')) {
      warnings.add(
        'No glasses: no surfer display or gesture controls. Use the Pi controls to start and stop recording.',
      );
    }
    if (!connected.contains('HR') && !connected.contains('ATLAS')) {
      warnings.add(
        'Only glasses are connected. Heart-rate and board measurements will not be recorded.',
      );
    } else {
      if (!connected.contains('HR')) {
        warnings.add('Heart rate will not be recorded or shown.');
      }
      if (!connected.contains('ATLAS')) {
        warnings.add('Atlas board measurements will not be recorded or shown.');
      }
    }
    for (final source in store.sources.where(
      (s) =>
          s['kind'] != 'GLASSES' &&
          s['connected'] == true &&
          s['data_available'] == false,
    )) {
      warnings.add(
        '${label(source['kind'])} is connected but has no fresh data. Measurements are recorded only when they arrive.',
      );
    }
    if (gear['wifi_connected'] != true) {
      warnings.add(
        'No Pi Wi-Fi: live upload is unavailable. Recording uses a limited local buffer; when full, capture stops and saved data is retained. Connect Wi-Fi later to upload.',
      );
    }
    if (warnings.isNotEmpty) {
      final accepted = await showDialog<bool>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Continue with these limitations?'),
          content: SingleChildScrollView(
            child: Text(warnings.map((w) => '• $w').join('\n\n')),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('Back'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('I understand — save equipment'),
            ),
          ],
        ),
      );
      if (accepted != true || !mounted) return;
    }
    await store.command('finish_equipment', {'review_token': token});
    if (mounted &&
        store.error == null &&
        store.equipment?['state'] == 'SAVED') {
      setState(() => reviewing = false);
      widget.onFinished?.call();
    }
  }
}
