// Synthetic replies; no real Bluetooth, accounts, network changes or uploads.
import 'dart:async';

import 'package:aerovision_dashboard/device_diagnostics_view.dart';
import 'package:aerovision_dashboard/device_setup_store.dart';
import 'package:aerovision_dashboard/device_setup_transport.dart';
import 'package:aerovision_dashboard/setup_diagnostics.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';

import 'device_setup_test.dart' show FakeSetup;

const scope = '10000000-0000-4000-8000-000000000001';
Map<String, dynamic> row(int sequence, [String code = 'SCAN_FAILED']) => {
  'event_id': '20000000-0000-4000-8000-${sequence.toString().padLeft(12, '0')}',
  'sequence': sequence,
  'at_ms': 100,
  'code': code,
  'level': 'WARN',
  'component': 'HUB',
  'message': 'private producer text must never be rendered',
};
Map<String, dynamic> journal({
  String id = scope,
  List<Map<String, dynamic>> items = const [],
  int latest = 0,
  int? next,
  bool truncated = false,
}) => {
  'version': 1,
  'diagnostics': {
    'scope_id': id,
    'now_ms': 1000,
    'latest_sequence': latest,
    'first_sequence': items.isEmpty ? latest + 1 : items.first['sequence'],
    'truncated': truncated,
    'health': [
      {'code': 'WIFI_OFF', 'component': 'HUB', 'level': 'WARN'},
    ],
    'items': items,
    'next_after': next,
  },
};

class DiagnosticPi extends FakeSetup {
  bool capable = true, fail = false;
  final cursors = <int>[];
  Completer<Map<String, dynamic>>? diagnosticPending;
  Map<String, dynamic> history = journal();
  @override
  Future<Map<String, dynamic>> connect() async => {
    ...await super.connect(),
    'diagnostics_supported': capable,
  };
  @override
  Future<Map<String, dynamic>> diagnostics(int after) async {
    cursors.add(after);
    if (fail) throw const DeviceSetupException('DISCONNECTED');
    return diagnosticPending?.future ?? history;
  }
}

void main() {
  test('pages merge without duplicates and raw producer text is discarded', () {
    final state = SetupDiagnosticState();
    expect(state.apply(journal(items: [row(1)], latest: 2, next: 1)), 1);
    state.apply(journal(items: [row(2, 'private unknown code')], latest: 2));
    state.apply(journal(items: [row(2)], latest: 2));
    expect(state.events.map((e) => e.sequence), [1, 2]);
    expect(state.events.first.message, diagnosticMessage('SCAN_FAILED'));
    state.apply(journal(items: [row(3, 'secret-token')], latest: 3));
    expect(state.events.last.code, 'UNKNOWN_DIAGNOSTIC');
    expect(state.events.last.message, isNot(contains('secret-token')));
    expect(state.health.single.keys, isNot(contains('message')));
  });

  test('owner scope rotation clears previous history and phone failures', () {
    final state = SetupDiagnosticState()
      ..phoneFailure('LOGIN_EXPIRED', backend: true);
    state.apply(journal(items: [row(1)], latest: 1));
    expect(state.local, hasLength(1));
    state.apply(journal(id: '30000000-0000-4000-8000-000000000001'));
    expect(state.local, isEmpty);
    expect(state.events, isEmpty);
    expect(state.latest, 0);
  });

  test('history is bounded and invalid replies leave previous data intact', () {
    final state = SetupDiagnosticState();
    state.apply(
      journal(
        items: [for (var i = 1; i <= 50; i++) row(i)],
        latest: 50,
        truncated: true,
      ),
    );
    state.apply(journal(items: [row(51)], latest: 51));
    expect(state.events, hasLength(50));
    expect(state.events.first.sequence, 2);
    expect(state.truncated, isTrue);
    final bad = journal(items: [row(52)..['at_ms'] = 1001], latest: 52);
    expect(() => state.apply(bad), throwsA(isA<DeviceSetupException>()));
    expect(state.latest, 51);
    expect(state.events.last.sequence, 51);
  });

  test(
    'authorized diagnostics work without Pi Wi-Fi or surfer assignment',
    () async {
      final pi = DiagnosticPi()..history = journal(items: [row(1)], latest: 1);
      final store = DeviceSetupStore(pi)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      expect(pi.cursors, isEmpty);
      await store.authorize();
      expect(store.authorized, isTrue);
      expect(store.account, isNull);
      expect(store.diagnostics.health.single['code'], 'WIFI_OFF');
      expect(store.diagnostics.events, hasLength(1));
      await store.refreshDiagnostics();
      expect(pi.cursors, [0, 1]);
      expect(store.diagnostics.events, hasLength(1));
      expect(pi.writes, 0);
    },
  );

  test(
    'old controllers receive no diagnostic command; read failure is isolated',
    () async {
      final pi = DiagnosticPi()..capable = false;
      final store = DeviceSetupStore(pi)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      expect(pi.cursors, isEmpty);
      store.disconnect();
      pi.capable = true;
      pi.fail = true;
      await store.connect();
      await store.authorize();
      expect(store.connected, isTrue);
      expect(store.authorized, isTrue);
      expect(store.error, isNull);
      expect(store.diagnostics.error, 'UNAVAILABLE');
    },
  );

  test('late BLE reply cannot repopulate a disconnected controller', () async {
    final pi = DiagnosticPi();
    final store = DeviceSetupStore(pi)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    await store.authorize();
    pi.diagnosticPending = Completer();
    final read = store.refreshDiagnostics();
    store.disconnect(reason: 'DISCONNECTED');
    pi.diagnosticPending!.complete(journal(items: [row(1)], latest: 1));
    await read;
    expect(store.diagnostics.events, isEmpty);
    expect(store.diagnostics.local.single.code, 'DISCONNECTED');
    expect(store.readingDiagnostics, isFalse);
  });

  test(
    'disposing during authorization diagnostics ignores the late response',
    () async {
      final pi = DiagnosticPi();
      final store = DeviceSetupStore(pi)..polling = false;
      await store.connect();
      pi.diagnosticPending = Completer();
      final authorization = store.authorize();
      await Future<void>.delayed(Duration.zero);
      expect(store.readingDiagnostics, isTrue);
      store.dispose();
      pi.diagnosticPending!.complete(journal(items: [row(1)], latest: 1));
      await authorization;
      expect(store.diagnostics.events, isEmpty);
    },
  );

  testWidgets(
    'panel shows local status before account assignment with bounded history',
    (tester) async {
      final pi = DiagnosticPi()..history = journal(items: [row(1)], latest: 1);
      final store = DeviceSetupStore(pi)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: SingleChildScrollView(
              child: DeviceDiagnosticsPanel(store: store),
            ),
          ),
        ),
      );
      await tester.tap(find.text('Device diagnostics'));
      await tester.pumpAndSettle();
      expect(find.text(diagnosticMessage('WIFI_OFF')), findsOneWidget);
      expect(find.text(diagnosticMessage('SCAN_FAILED')), findsOneWidget);
      expect(find.textContaining('private producer'), findsNothing);
      expect(tester.getSize(find.byType(ListView)).height, 220);
      expect(tester.takeException(), isNull);
    },
  );
}
