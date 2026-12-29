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
  final sent = <Map<String, dynamic>>[];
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
      'saved_wifi_supported': true,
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
    sent.add(Map.of(command));
    return answer;
  }

  @override
  void disconnect() {
    disconnects++;
  }
}

Map<String, dynamic> equipmentReply({
  bool connected = false,
  String state = 'READY',
  String token = 'a',
}) => {
  ...reply(),
  'equipment': {
    'version': 1,
    'state': state,
    'kind': 'HR',
    'error': null,
    'session_open': false,
    'wifi_connected': false,
    'can_continue': connected,
    'review_token': token * 64,
    'sources': [
      for (final kind in ['GLASSES', 'ATLAS', 'HR'])
        {
          'kind': kind,
          'name': kind == 'HR' && connected ? 'Synthetic HR' : null,
          'address': kind == 'HR' && connected ? 'AA:BB:CC:DD:EE:01' : null,
          'connected': kind == 'HR' && connected,
          'data_available': kind == 'HR' && connected,
          'status': kind == 'HR' && connected ? 'LIVE' : 'NOT_SELECTED',
        },
    ],
    'candidates': [
      {
        'kind': 'HR',
        'name': 'Synthetic HR',
        'address': 'AA:BB:CC:DD:EE:01',
        'rssi': -45,
      },
    ],
  },
};

class FakeEquipment extends FakeSetup {
  FakeEquipment() {
    answer = equipmentReply();
  }
  final commands = <Map<String, dynamic>>[];
  @override
  Future<Map<String, dynamic>> connect() async => {
    ...await super.connect(),
    'equipment_supported': true,
  };
  @override
  Future<Map<String, dynamic>> send(Map<String, dynamic> command) async {
    commands.add(Map.of(command));
    if (command['op'] == 'connect_equipment') {
      answer = equipmentReply(connected: true);
    }
    if (command['op'] == 'finish_equipment') {
      if (command['review_token'] != answer['equipment']['review_token']) {
        return {...answer, 'error': 'CONFIGURATION_CHANGED'};
      }
      answer = equipmentReply(connected: true, state: 'SAVED');
    }
    return answer;
  }
}

void main() {
  testWidgets(
    'current Wi-Fi survives phone reconnect and hides network choices until Change',
    (tester) async {
      final port = FakeSetup()..wifiReady = true;
      port.answer['wifi_link'] = {
        'state': 'CONNECTED',
        'ssid': 'Synthetic current',
        'internet_available': true,
      };
      port.answer['status']['networks'] = [
        {
          'ssid': 'Synthetic other',
          'security': 'wpa2',
          'rssi': -40,
          'saved': false,
        },
      ];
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
      expect(find.text('Connected · Synthetic current'), findsOneWidget);
      expect(find.text('Synthetic other'), findsNothing);
      expect(find.byType(TextField), findsNothing);
      await tester.ensureVisible(find.text('Change network'));
      await tester.tap(find.text('Change network'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Synthetic other'));
      await tester.tap(find.text('Synthetic other'));
      await tester.pumpAndSettle();
      expect(find.text('Password for Synthetic other'), findsOneWidget);
      expect(find.byType(TextField), findsOneWidget);
      final rowY = tester.getTopLeft(find.text('Synthetic other')).dy;
      final passwordY = tester.getTopLeft(find.byType(TextField)).dy;
      expect(passwordY, greaterThan(rowY));
      expect(passwordY - rowY, lessThan(140));
      await tester.ensureVisible(find.text('Connect to Synthetic other'));
      await tester.tap(find.text('Connect to Synthetic other'));
      await tester.pumpAndSettle();
      expect(port.sent.where((c) => c['op'] == 'connect_wifi'), isEmpty);
      expect(find.text('Use 8–63 printable characters.'), findsOneWidget);
      await tester.ensureVisible(find.byType(TextField));
      await tester.enterText(find.byType(TextField), 'synthetic-password');
      port.answer['wifi_link'] = {
        'state': 'CONNECTED',
        'ssid': null,
        'internet_available': true,
      };
      port.answer['status']['state'] = 'CONNECTED';
      port.answer['status']['connection'] = {
        'ssid': 'Synthetic other',
        'internet_available': true,
      };
      await tester.ensureVisible(find.text('Connect to Synthetic other'));
      await tester.tap(find.text('Connect to Synthetic other'));
      await tester.pumpAndSettle();
      expect(port.sent.last['op'], 'connect_wifi');
      expect(find.text('Change network'), findsOneWidget);
      expect(find.byType(TextField), findsNothing);
      port.answer['wifi_link'] = {
        'state': 'OFF',
        'ssid': null,
        'internet_available': false,
      };
      port.answer['status']['state'] =
          'CONNECTED'; // Historical command must not override current link.
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
      expect(find.text('Wi-Fi is off'), findsOneWidget);
      expect(find.text('Connected · Synthetic current'), findsNothing);
      port.answer['status']['error'] = 'CONNECT_TIMEOUT';
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
      final error = find.textContaining(
        'The Pi could not confirm the requested network.',
      );
      expect(error, findsOneWidget);
      expect(
        find.ancestor(of: error, matching: find.byType(Card)),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'recording blockers are explicit and Wi-Fi precedes final setup review',
    (tester) async {
      final port = FakeEquipment();
      port.answer['equipment']['configuration_pending'] = true;
      port.answer['equipment']['surfer_signed_in'] = false;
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
      await tester.tap(find.text('Authorize device setup'));
      await tester.pumpAndSettle();
      expect(find.textContaining('Setup has unsaved changes.'), findsOneWidget);
      expect(find.textContaining('Surfer sign-in required'), findsOneWidget);
      expect(
        tester.getTopLeft(find.text('Pi Wi-Fi')).dy,
        lessThan(tester.getTopLeft(find.text('Continue')).dy),
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
  test(
    'invalid live Wi-Fi state cannot authorize and disconnect clears its SSID',
    () async {
      final port = FakeSetup();
      final store = DeviceSetupStore(port)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      port.answer['wifi_link'] = {
        'state': 'OFF',
        'ssid': 'Synthetic private',
        'internet_available': true,
      };
      await store.authorize();
      expect(store.authorized, isFalse);
      expect(store.error, 'INVALID_REPLY');
      port.answer['wifi_link'] = {
        'state': 'CONNECTED',
        'ssid': 'Synthetic private',
        'internet_available': false,
      };
      await store.authorize();
      expect(store.wifiLink?['ssid'], 'Synthetic private');
      store.disconnect();
      expect(store.wifiLink, isNull);
    },
  );
  test('protected capabilities refresh controls without replacing authorization mode', () async {
    final port = FakeSetup();
    final store = DeviceSetupStore(port)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    port.answer['capabilities'] = {
      'scan_available': true,
      'configure_available': true,
      'wifi_reason': 'WIFI_OFF',
      'controls': 'READ_ONLY',
    };
    await store.authorize();
    expect(store.authorized, isTrue);
    expect(store.info!['configure_available'], isTrue);
    expect(store.pairingEnabled, isTrue);
    port.answer['capabilities']['scan_available'] = 'invalid';
    await store.refresh();
    expect(store.error, 'INVALID_REPLY');
  });
  test('malformed saved flags cannot authorize a phone', () async {
    final port = FakeSetup();
    port.answer['status']['networks'] = [
      {'ssid': 'Synthetic', 'security': 'wpa2', 'rssi': -40, 'saved': 'yes'},
    ];
    final store = DeviceSetupStore(port)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    await store.authorize();
    expect(store.authorized, isFalse);
    expect(store.error, 'INVALID_REPLY');
  });
  testWidgets(
    'saved Wi-Fi selection sends only its SSID and manual edits require a password',
    (tester) async {
      final port = FakeSetup()..wifiReady = true;
      port.answer['status']['networks'] = [
        {
          'ssid': 'Synthetic saved',
          'security': 'wpa2',
          'rssi': -40,
          'saved': true,
        },
      ];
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
      await tester.ensureVisible(find.text('Find Wi-Fi networks'));
      await tester.tap(find.text('Find Wi-Fi networks'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Synthetic saved'));
      await tester.tap(find.text('Synthetic saved'));
      await tester.pumpAndSettle();
      expect(find.byType(TextField), findsNothing);
      await tester.ensureVisible(find.text('Connect using saved Wi-Fi'));
      await tester.tap(find.text('Connect using saved Wi-Fi'));
      await tester.pumpAndSettle();
      expect(port.sent.last['op'], 'connect_saved_wifi');
      expect(port.sent.last['ssid'], 'Synthetic saved');
      expect(port.sent.last.keys.toSet(), {
        'version',
        'request_id',
        'op',
        'ssid',
      });
      await tester.ensureVisible(find.text('Add network manually'));
      await tester.tap(find.text('Add network manually'));
      await tester.pumpAndSettle();
      await tester.enterText(find.byType(TextField).first, 'Synthetic new');
      await tester.pumpAndSettle();
      expect(find.text('Password for this network'), findsOneWidget);
      expect(find.text('Connect using saved Wi-Fi'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );
  test('equipment data must contain three distinct typed sources before authorization', () async {
    final port = FakeEquipment();
    port.answer['equipment']['sources'][1]['kind'] = 'GLASSES';
    final store = DeviceSetupStore(port)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    await store.authorize();
    expect(store.authorized, isFalse);
    expect(store.error, 'INVALID_REPLY');
  });
  testWidgets(
    'phone equipment selection requires an explicit connect and warns only on Finish',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final port = FakeEquipment();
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
      await tester.tap(find.text('Authorize device setup'));
      await tester.pumpAndSettle();
      expect(find.text('Find Glasses'), findsOneWidget);
      expect(find.text('Find Atlas'), findsOneWidget);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, 'Continue'))
            .onPressed,
        isNull,
      );
      expect(
        find.byType(TextField),
        findsNothing,
      ); // Manual Wi-Fi does not present broken inputs.
      await tester.ensureVisible(find.text('Find HR band'));
      await tester.tap(find.text('Find HR band'));
      await tester.pumpAndSettle();
      expect(port.commands.last['op'], 'scan_equipment');
      expect(port.commands.last['kind'], 'HR');
      expect(find.text('Continue with these limitations?'), findsNothing);
      await tester.ensureVisible(find.text('Connect'));
      await tester.tap(find.text('Connect'));
      await tester.pumpAndSettle();
      expect(port.commands.last['address'], 'AA:BB:CC:DD:EE:01');
      await tester.ensureVisible(find.text('Continue'));
      await tester.tap(find.text('Continue'));
      await tester.pumpAndSettle();
      expect(find.text('Continue with these limitations?'), findsNothing);
      await tester.ensureVisible(find.text('Finish equipment setup'));
      await tester.tap(find.text('Finish equipment setup'));
      await tester.pumpAndSettle();
      expect(find.textContaining('No glasses:'), findsOneWidget);
      expect(find.textContaining('limited local buffer'), findsOneWidget);
      expect(
        port.commands.where((c) => c['op'] == 'finish_equipment'),
        isEmpty,
      );
      await tester.tap(find.text('I understand — save equipment'));
      await tester.pumpAndSettle();
      expect(port.commands.last['op'], 'finish_equipment');
      expect(port.commands.last['review_token'], 'a' * 64);
      expect(
        find.text('Equipment saved. Recording has not started.'),
        findsOneWidget,
      );
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    },
  );
  test(
    'a new equipment connection clears pending scan data on phone disconnect',
    () async {
      final port = FakeEquipment();
      final store = DeviceSetupStore(port)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      expect(store.candidates, hasLength(1));
      store.disconnect();
      expect(store.equipment, isNull);
      expect(store.candidates, isEmpty);
    },
  );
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
      await tester.ensureVisible(find.text('Find Wi-Fi networks'));
      await tester.tap(find.text('Find Wi-Fi networks'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Add network manually'));
      await tester.tap(find.text('Add network manually'));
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
      await tester.ensureVisible(find.text('Find Wi-Fi networks'));
      await tester.tap(find.text('Find Wi-Fi networks'));
      await tester.pumpAndSettle();
      await tester.ensureVisible(find.text('Add network manually'));
      await tester.tap(find.text('Add network manually'));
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
      expect(find.byType(TextField), findsNothing);
      final findWifi = tester.widget<OutlinedButton>(
        find.widgetWithText(OutlinedButton, 'Find Wi-Fi networks'),
      );
      expect(findWifi.onPressed, isNull);
      await tester.pumpWidget(const SizedBox()); // Dispose the poll timer.
    },
  );
}
