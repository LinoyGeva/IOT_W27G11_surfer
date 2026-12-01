// Synthetic connection-state sequences; no Bluetooth hardware is involved.

import 'package:flutter_blue_plus/flutter_blue_plus.dart';
import 'package:flutter_test/flutter_test.dart';

import 'package:garmin_hrm_test/ble_connection.dart';

const connected = BluetoothConnectionState.connected;
const disconnected = BluetoothConnectionState.disconnected;

Future<int> countDisconnections(List<BluetoothConnectionState> states) =>
    disconnections(Stream.fromIterable(states)).length;

void main() {
  test('ignores the replayed disconnected state before connecting', () async {
    expect(await countDisconnections([disconnected, connected]), 0);
  });

  test('reports a disconnect after a connection', () async {
    expect(await countDisconnections([disconnected, connected, disconnected]), 1);
  });

  test('reports each disconnect once across reconnects', () async {
    expect(
      await countDisconnections(
        [connected, disconnected, disconnected, connected, disconnected],
      ),
      2,
    );
  });
}
