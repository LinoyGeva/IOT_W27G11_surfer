import 'package:material_ui/material_ui.dart';

import 'device_setup_store.dart';

class PiSessionIndicator extends StatelessWidget {
  const PiSessionIndicator({
    super.key,
    required this.store,
    required this.openSetup,
  });
  final DeviceSetupStore store;
  final VoidCallback openSetup;
  @override
  Widget build(BuildContext context) {
    final state = store.sessionState;
    final recording = state == 'RECORDING', paused = state == 'PAUSED';
    final label = recording
        ? 'Recording'
        : paused
        ? 'Paused'
        : store.connected
        ? 'Pi connected'
        : store.lastSessionState == 'RECORDING' ||
              store.lastSessionState == 'PAUSED'
        ? 'Check session'
        : 'Connect Pi';
    final color = recording
        ? const Color(0xffbf2e36)
        : paused
        ? const Color(0xff946100)
        : null;
    return TextButton.icon(
      onPressed: openSetup,
      icon: Icon(
        recording
            ? Icons.fiber_manual_record
            : paused
            ? Icons.pause_circle
            : store.connected
            ? Icons.bluetooth_connected
            : Icons.bluetooth_disabled,
        color: color,
        size: 18,
      ),
      label: Text(label, style: TextStyle(color: color)),
    );
  }
}

class DeviceHome extends StatelessWidget {
  const DeviceHome({
    super.key,
    required this.store,
    required this.name,
    required this.openSetup,
    required this.openHistory,
    this.coach = false,
    this.setupConfirmation,
  });
  final DeviceSetupStore store;
  final String name;
  final bool coach;
  final String? setupConfirmation;
  final VoidCallback openSetup, openHistory;
  @override
  Widget build(BuildContext context) => SingleChildScrollView(
    padding: const EdgeInsets.all(20),
    child: Align(
      alignment: Alignment.topCenter,
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 680),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Text(
              'Hello, $name',
              style: Theme.of(context).textTheme.headlineSmall,
            ),
            const SizedBox(height: 16),
            Card(
              child: Padding(
                padding: const EdgeInsets.all(20),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.stretch,
                  children: [
                    Text(
                      coach ? 'Device setup' : 'Your Pi',
                      style: Theme.of(context).textTheme.titleLarge,
                    ),
                    if (coach && setupConfirmation != null)
                      Text(setupConfirmation!),
                    if (!coach && store.assignedName != null)
                      Text(
                        '${store.authorized ? 'Connected for' : 'Last connected for'} ${store.assignedName}',
                      ),
                    if (!coach)
                      Align(
                        alignment: Alignment.centerLeft,
                        child: PiSessionIndicator(
                          store: store,
                          openSetup: openSetup,
                        ),
                      ),
                    if (!coach)
                      Text(switch (store.sessionState) {
                        'RECORDING' =>
                          'Recording on the Pi. Tap the glasses to pause.',
                        'PAUSED' => 'The session is paused. Tap to resume, or swipe to end and save.',
                        'IDLE' => 'No recording is running. Tap the glasses to start when setup is complete.',
                        _ =>
                          store.lastSessionState == 'RECORDING' ||
                                  store.lastSessionState == 'PAUSED'
                              ? 'A session was last seen open. Reconnect to check its current state; the Pi can continue without this phone.'
                              : 'Connect a Pi to choose its surfer, equipment and optional Wi-Fi.',
                      }),
                    if (coach)
                      const Text(
                        'Set up devices one at a time. Each Pi keeps its assigned surfer after the phone disconnects.',
                      ),
                    const SizedBox(height: 16),
                    FilledButton(
                      onPressed: openSetup,
                      child: const Text('Connect a device'),
                    ),
                  ],
                ),
              ),
            ),
            const SizedBox(height: 12),
            OutlinedButton(
              onPressed: openHistory,
              child: const Text('Session history'),
            ),
          ],
        ),
      ),
    ),
  );
}
