// Synthetic transport replies only. No Bluetooth, real passwords or backend writes.
import 'dart:async';
import 'dart:convert';
import 'dart:typed_data';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/device_setup_transport.dart';
import 'package:aerovision_dashboard/device_setup_store.dart';
import 'package:aerovision_dashboard/device_setup_page.dart';

Map<String, dynamic> reply([String state = 'UNCONFIGURED']) => {
  'version': 1,
  'error': null,
  'status': {
    'version': 1,
    'state': state,
    'networks': <Map<String, dynamic>>[],
    'connection': null,
    'error': null,
  },
};

class FakeSetup extends DeviceSetupTransport {
  @override
  bool supported = true;
  bool paired = true;
  bool wifiReady = false;
  int connects = 0, writes = 0, disconnects = 0;
  Completer<Map<String, dynamic>>? pending;
  Map<String, dynamic> answer = reply();
  @override
  Future<Map<String, dynamic>> connect() async {
    connects++;
    return {
      'version': 1,
      'wire_version': 1,
      'controls': paired ? 'ANDROID_AUTHENTICATED_PAIRING' : 'READ_ONLY',
      'scan_available': wifiReady,
      'configure_available': wifiReady,
      'wifi_reason': wifiReady ? null : 'WIFI_OFF',
    };
  }

  @override
  Future<Map<String, dynamic>> authorize() async => answer;
  @override
  Future<Map<String, dynamic>> refresh() =>
      pending?.future ?? Future.value(answer);
  @override
  Future<Map<String, dynamic>> send(Map<String, dynamic> command) async {
    writes++;
    return answer;
  }

  @override
  void disconnect() {
    disconnects++;
  }
}

void main() {
  test('spontaneous Bluetooth loss clears private setup state and reports reconnect', () async {
    final port = FakeSetup();
    final store = DeviceSetupStore(port)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    await store.authorize();
    port.onDisconnect!();
    expect(store.connected, isFalse);
    expect(store.authorized, isFalse);
    expect(store.status, isNull);
    expect(store.error, 'DISCONNECTED');
  });
  testWidgets(
    'phone layout fits 390px and clears the password when disconnecting',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final port = FakeSetup()..wifiReady = true;
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: DeviceSetupPage(
              verified: true,
              active: true,
              transport: port,
            ),
          ),
        ),
      );
      await tester.tap(find.text('Find Pi'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Authorize Wi-Fi controls'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.byType(TextField).last);
      await tester.enterText(
        find.byType(TextField).last,
        'synthetic-local-password',
      );
      await tester.ensureVisible(find.text('Disconnect phone'));
      await tester.tap(find.text('Disconnect phone'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Find Pi'));
      await tester.tap(find.text('Find Pi'));
      await tester.pumpAndSettle();
      await tester.tap(find.text('Authorize Wi-Fi controls'));
      await tester.pumpAndSettle();
      expect(
        tester.widget<TextField>(find.byType(TextField).last).controller!.text,
        isEmpty,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    },
  );
  test('command bytes fit minimum ATT writes and preserve UTF-8', () {
    final command = {
      'version': 1,
      'ssid': 'תחרות é',
      'password': 'synthetic-only',
    };
    final chunks = setupCommandFrames(command);
    expect(chunks.every((chunk) => chunk.length <= 20), isTrue);
    final bytes = Uint8List.fromList(chunks.expand((chunk) => chunk).toList());
    expect(bytes[0], 1);
    expect(
      ByteData.sublistView(bytes).getUint16(1, Endian.little),
      bytes.length - 3,
    );
    expect(jsonDecode(utf8.decode(bytes.sublist(3))), command);
    expect(
      () => setupCommandFrames({'oversize': 'x' * 4096}),
      throwsA(isA<DeviceSetupException>()),
    );
  });
  test('status pages validate lengths, offsets, versions and UTF-8', () {
    final bytes = Uint8List.fromList([1, 3, 0, 0, 0, 65, 66, 67]);
    expect(SetupPage(bytes).data, [65, 66, 67]);
    expect(
      () => SetupPage(Uint8List.fromList([1, 3, 0, 3, 0, 65])),
      throwsA(isA<DeviceSetupException>()),
    );
    expect(
      () => SetupPage(Uint8List.fromList([1, 0, 33, 0, 0, 65])),
      throwsA(isA<DeviceSetupException>()),
    );
    expect(
      () => setupJson(Uint8List.fromList([0xc3, 0x28])),
      throwsA(isA<DeviceSetupException>()),
    );
  });
  test(
    'BLE discovery succeeds when Pi Wi-Fi is off; writes need authorization',
    () async {
      final port = FakeSetup();
      final store = DeviceSetupStore(port)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      expect(store.connected, isTrue);
      expect(store.info!['wifi_reason'], 'WIFI_OFF');
      await store.command('scan_wifi');
      expect(port.writes, 0);
      expect(store.error, 'UNAUTHORIZED');
      await store.authorize();
      await store.command('scan_wifi');
      expect(port.writes, 1);
    },
  );
  test(
    'late status cannot repopulate a disconnected or replaced phone connection',
    () async {
      final port = FakeSetup();
      final store = DeviceSetupStore(port)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      port.pending = Completer();
      final operation = store.refresh();
      store.disconnect();
      await store.connect();
      port.pending!.complete(reply('CONNECTED'));
      await operation;
      expect(store.status, isNull);
      expect(store.authorized, isFalse);
      expect(store.connected, isTrue);
    },
  );
  test(
    'malformed status fails safely and does not authorize a phone',
    () async {
      final port = FakeSetup()
        ..answer = {
          'version': 1,
          'status': {
            'version': 1,
            'state': 'SCAN_COMPLETE',
            'networks': 'invalid',
          },
        };
      final store = DeviceSetupStore(port)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      expect(store.error, 'INVALID_REPLY');
      expect(store.authorized, isFalse);
    },
  );
  test('read-only mode never enables protected commands', () async {
    final port = FakeSetup()..paired = false;
    final store = DeviceSetupStore(port)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    await store.authorize();
    expect(store.authorized, isFalse);
    expect(store.error, 'UNAUTHORIZED');
  });
  testWidgets('unverified accounts cannot open the browser chooser', (
    tester,
  ) async {
    final port = FakeSetup();
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: DeviceSetupPage(verified: false, active: true, transport: port),
        ),
      ),
    );
    final button = tester.widget<FilledButton>(
      find.widgetWithText(FilledButton, 'Find Pi'),
    );
    expect(button.onPressed, isNull);
    expect(port.connects, 0);
  });
  testWidgets(
    'browser page shows BLE connection independently of Wi-Fi and keeps passwords disabled without permission',
    (tester) async {
      final port = FakeSetup();
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: DeviceSetupPage(
              verified: true,
              active: true,
              transport: port,
            ),
          ),
        ),
      );
      await tester.tap(find.text('Find Pi'));
      await tester.pumpAndSettle();
      expect(find.text('Phone → Pi: connected over Bluetooth'), findsOneWidget);
      expect(
        find.textContaining('Wi-Fi is off; Bluetooth remains connected'),
        findsOneWidget,
      );
      await tester.tap(find.text('Authorize Wi-Fi controls'));
      await tester.pumpAndSettle();
      final field = tester.widget<TextField>(find.byType(TextField).last);
      expect(field.enabled, isFalse);
      await tester.pumpWidget(const SizedBox()); // Dispose the poll timer.
    },
  );
}
