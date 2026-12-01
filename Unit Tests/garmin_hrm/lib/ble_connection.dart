import 'dart:async';

import 'package:flutter_blue_plus/flutter_blue_plus.dart';

/// Reports progress as human-readable status lines.
typedef StatusCallback = void Function(String status);

/// Scans for the first device advertising [service] and connects to it.
///
/// Throws [TimeoutException] when no such device is found within [scanTimeout].
Future<BluetoothDevice> connectToDevice({
  required Guid service,
  required StatusCallback onStatus,
  Duration scanTimeout = const Duration(seconds: 15),
}) async {
  if (!await FlutterBluePlus.isSupported) {
    throw UnsupportedError('Bluetooth LE is not supported on this device.');
  }

  onStatus('Waiting for Bluetooth to be turned on...');
  await FlutterBluePlus.adapterState
      .firstWhere((state) => state == BluetoothAdapterState.on);

  onStatus('Scanning for a device advertising $service...');
  final device = await _scanForFirst(service, scanTimeout);

  onStatus('Connecting to ${deviceLabel(device)}...');
  await device.connect(license: License.nonprofit);
  onStatus('Connected to ${deviceLabel(device)}.');
  return device;
}

Future<BluetoothDevice> _scanForFirst(Guid service, Duration timeout) async {
  final found = Completer<BluetoothDevice>();
  final subscription = FlutterBluePlus.onScanResults.listen((results) {
    if (results.isNotEmpty && !found.isCompleted) {
      found.complete(results.first.device);
    }
  });

  try {
    await FlutterBluePlus.startScan(withServices: [service], timeout: timeout);
    return await found.future.timeout(
      timeout,
      onTimeout: () => throw TimeoutException(
        'No device advertising $service found. Wear the band and restart.',
      ),
    );
  } finally {
    await subscription.cancel();
    await FlutterBluePlus.stopScan();
  }
}

/// Name and address of [device], for status messages.
String deviceLabel(BluetoothDevice device) {
  final name = device.platformName.isEmpty ? '(unnamed)' : device.platformName;
  return '$name (${device.remoteId})';
}

/// Emits once each time [states] goes from connected to disconnected.
///
/// `BluetoothDevice.connectionState` replays the current state on listen
/// (`disconnected` before the first connection), so a disconnected state is
/// only reported after a connected state has been seen.
Stream<void> disconnections(Stream<BluetoothConnectionState> states) async* {
  var wasConnected = false;
  await for (final state in states) {
    if (state == BluetoothConnectionState.connected) {
      wasConnected = true;
    } else if (state == BluetoothConnectionState.disconnected && wasConnected) {
      wasConnected = false;
      yield null;
    }
  }
}
