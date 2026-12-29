// Synthetic dashboard/BLE replies; no Bluetooth, user credentials or backend writes.
import 'dart:async';

import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/device_setup_store.dart';
import 'package:aerovision_dashboard/preferences.dart';
import 'package:aerovision_dashboard/shell.dart';

import 'device_setup_test.dart' as setup;
import 'settings_shell_test.dart' as settings;

const surferA = '00000000-0000-4000-8000-000000000901';
const surferB = '00000000-0000-4000-8000-000000000902';
const coachId = '00000000-0000-4000-8000-000000000903';

class LinkedPi extends setup.FakeSetup {
  LinkedPi({String? owner, String session = 'IDLE'}) {
    answer = setup.equipmentReply(connected: true);
    answer['equipment']['configuration_pending'] = false;
    answer['account'] = {
      'version': 1,
      'state': 'IDLE',
      'error': null,
      'device_id': '00000000-0000-4000-8000-000000000999',
      'current_user_id': owner,
      'device_authorized': owner != null,
      'session_state': session,
      'challenge': null,
      'activation': null,
    };
  }
  String? target;
  int handovers = 0;
  @override
  Future<Json> connect() async => {
    ...await super.connect(),
    'equipment_supported': true,
    'account_supported': true,
  };
  @override
  Future<Json> send(Json command) async {
    sent.add(Map.of(command));
    final account = answer['account'] as Json;
    switch (command['op']) {
      case 'prepare_surfer_login':
        target = command['user_id'] as String;
        account['state'] = 'PREPARED';
        account['challenge'] = {
          'payload': 'c3ludGhldGlj',
          'signature': 'c2lnbmF0dXJl',
          'public_key': 'cHVibGlj',
        };
      case 'connect_surfer':
        final different = account['current_user_id'] != target;
        if (different &&
            account['session_state'] != 'IDLE' &&
            command['confirm_end'] != true) {
          return {...answer, 'error': 'SESSION_CONFIRMATION_REQUIRED'};
        }
        if (different && account['session_state'] != 'IDLE') {
          handovers++;
          account['session_state'] = 'IDLE';
        }
        account['current_user_id'] = target;
        account['device_authorized'] = true;
        account['state'] = 'CONNECTED';
        account['challenge'] = null;
      case 'cancel_surfer_login':
        account['state'] = 'IDLE';
        account['challenge'] = null;
      case 'finish_equipment':
        answer['equipment']['state'] = 'SAVED';
        answer['equipment']['configuration_pending'] = false;
    }
    return answer;
  }
}

class DeviceApi extends settings.SettingsApi {
  DeviceApi(super.role);
  final requests = <String>[];
  @override
  Future<List<Json>> list(String path) async {
    if (path == '/controller/surfers') {
      requests.add(path);
      return [
        {
          'user': {'user_id': surferB, 'display_name': 'Ungrouped Dana'},
          'matching_groups': [],
        },
      ];
    }
    if (path.startsWith('/surfers')) {
      return [
        {
          'user': {'user_id': surferA, 'display_name': 'Synthetic Shelly'},
          'matching_groups': [
            {'group_id': 'west', 'group_name': 'West team'},
          ],
        },
        {
          'user': {'user_id': surferB, 'display_name': 'Synthetic Dana'},
          'matching_groups': [
            {'group_id': 'east', 'group_name': 'East team'},
          ],
        },
      ];
    }
    return super.list(path);
  }

  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    if (path.startsWith('/controller/handoffs')) {
      requests.add(path);
      return path.endsWith('/commit')
          ? {'accepted': true}
          : {
              'grant': {
                'payload': 'c3ludGhldGljLWdyYW50',
                'signature': 'c2lnbmF0dXJl',
              },
            };
    }
    return super.request(method, path, body);
  }
}

Future<void> shell(WidgetTester tester, DeviceApi api, LinkedPi pi) async {
  final preferences = PreferencesStore(api)..accept(api.response);
  addTearDown(preferences.dispose);
  addTearDown(api.dispose);
  final me = settings.profile(api.role);
  me['user']['user_id'] = api.role == 'coach' ? coachId : surferA;
  me['user']['display_name'] = api.role == 'coach'
      ? 'Synthetic Coach'
      : 'Synthetic Shelly';
  await tester.pumpWidget(
    MaterialApp(
      home: DashboardShell(
        api: api,
        me: me,
        preferences: preferences,
        refreshProfile: () async {},
        profileSaved: (_) {},
        signOut: () async {},
        deviceTransport: pi,
      ),
    ),
  );
  await tester.pumpAndSettle();
}

void main() {
  test(
    'same-surfer reconnect keeps a paused session and uses no second login',
    () async {
      final pi = LinkedPi(owner: surferA, session: 'PAUSED');
      final store = DeviceSetupStore(pi)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      var prompts = 0;
      expect(
        await store.connectSurfer(
          surferA,
          request: (_, _) async => {
            'grant': {'payload': 'synthetic', 'signature': 'synthetic'},
          },
          confirmHandover: () async {
            prompts++;
            return false;
          },
        ),
        isTrue,
      );
      expect(prompts, 0);
      expect(pi.handovers, 0);
      expect(store.sessionState, 'PAUSED');
      expect(pi.sent.last['confirm_end'], isFalse);
    },
  );
  test('another surfer must confirm; declining preserves the session and confirmation ends it', () async {
    final pi = LinkedPi(owner: surferA, session: 'RECORDING');
    final store = DeviceSetupStore(pi)..polling = false;
    addTearDown(store.dispose);
    await store.connect();
    await store.authorize();
    var brokerCalls = 0;
    Future<Json> broker(String path, Json body) async {
      brokerCalls++;
      return {
        'grant': {'payload': 'synthetic', 'signature': 'synthetic'},
      };
    }

    expect(
      await store.connectSurfer(
        surferB,
        request: broker,
        confirmHandover: () async => false,
      ),
      isFalse,
    );
    expect(brokerCalls, 0);
    expect(pi.handovers, 0);
    expect(store.account?['current_user_id'], surferA);
    expect(
      await store.connectSurfer(
        surferB,
        request: broker,
        confirmHandover: () async => true,
      ),
      isTrue,
    );
    expect(pi.handovers, 1);
    expect(
      pi.sent.where((c) => c['op'] == 'connect_surfer').single['confirm_end'],
      isTrue,
    );
    expect(store.sessionState, 'IDLE');
    expect(store.account?['current_user_id'], surferB);
  });
  test(
    'a delayed backend reply never signs in a replacement BLE connection',
    () async {
      final pi = LinkedPi();
      final store = DeviceSetupStore(pi)..polling = false;
      addTearDown(store.dispose);
      await store.connect();
      await store.authorize();
      final reply = Completer<Json>();
      final requested = Completer<void>();
      final operation = store.connectSurfer(
        surferA,
        request: (_, _) {
          requested.complete();
          return reply.future;
        },
        confirmHandover: () async => true,
      );
      await requested.future;
      store.disconnect();
      await store.connect();
      reply.complete({
        'grant': {'payload': 'synthetic', 'signature': 'synthetic'},
      });
      expect(await operation, isFalse);
      expect(pi.sent.where((c) => c['op'] == 'connect_surfer'), isEmpty);
      expect(store.authorized, isFalse);
    },
  );
  testWidgets(
    'Find Pi connects the current surfer, Finish returns Home, and session status stays visible elsewhere',
    (tester) async {
      tester.view.physicalSize = const Size(390, 844);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final api = DeviceApi('surfer'), pi = LinkedPi();
      await shell(tester, api, pi);
      await settings.click(
        tester,
        find.widgetWithText(FilledButton, 'Connect a device'),
      );
      await settings.click(tester, find.text('Find Pi'));
      expect(pi.target, surferA);
      expect(find.text('Connected for Synthetic Shelly'), findsOneWidget);
      expect(find.text('Authorize device setup'), findsNothing);
      expect(find.text('Sign in surfer'), findsNothing);
      await settings.click(tester, find.text('Continue'));
      await settings.click(tester, find.text('Finish equipment setup'));
      await settings.click(tester, find.text('I understand — save equipment'));
      expect(find.text('AeroVision · Home'), findsOneWidget);
      pi.answer['account']['session_state'] = 'RECORDING';
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
      expect(find.text('Recording'), findsWidgets);
      await settings.navigate(tester, 'Groups');
      expect(
        find.text('Recording'),
        findsOneWidget,
      ); // Header remains outside setup/Home.
      pi.answer['account']['session_state'] = 'PAUSED';
      await tester.pump(const Duration(seconds: 2));
      await tester.pumpAndSettle();
      expect(find.text('Paused'), findsOneWidget);
      expect(tester.takeException(), isNull);
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'coach menu offers device setup and nested group surfers determine the recording owner',
    (tester) async {
      final api = DeviceApi('coach'), pi = LinkedPi();
      await shell(tester, api, pi);
      await settings.navigate(tester, 'Connect a device');
      expect(find.text('West team'), findsOneWidget);
      expect(find.text('East team'), findsOneWidget);
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, 'Find Pi'))
            .onPressed,
        isNull,
      );
      await settings.click(tester, find.text('East team'));
      await settings.click(tester, find.text('Synthetic Dana'));
      await settings.click(tester, find.text('Find Pi'));
      expect(pi.target, surferB);
      expect(pi.target, isNot(coachId));
      expect(find.text('Connected for Synthetic Dana'), findsOneWidget);
      expect(api.requests, contains('/controller/handoffs'));
      await settings.click(tester, find.text('Continue'));
      await settings.click(tester, find.text('Finish equipment setup'));
      await settings.click(tester, find.text('I understand — save equipment'));
      expect(find.text('AeroVision · Home'), findsOneWidget);
      expect(find.text('Setup complete for Synthetic Dana.'), findsOneWidget);
      expect(find.text('Recording'), findsNothing);
      expect(find.text('Paused'), findsNothing);
      await settings.click(
        tester,
        find.widgetWithText(FilledButton, 'Connect a device'),
      );
      expect(
        tester
            .widget<FilledButton>(find.widgetWithText(FilledButton, 'Find Pi'))
            .onPressed,
        isNull,
      );
      await settings.click(tester, find.text('West team'));
      await settings.click(tester, find.text('Synthetic Shelly'));
      await settings.click(tester, find.text('Find Pi'));
      expect(pi.target, surferA);
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'admin selects an ungrouped surfer and returns Home without session status',
    (tester) async {
      final api = DeviceApi('admin'), pi = LinkedPi();
      await shell(tester, api, pi);
      await settings.navigate(tester, 'Connect a device');
      expect(api.requests, contains('/controller/surfers'));
      expect(find.text('Ungrouped Dana'), findsOneWidget);
      await settings.click(tester, find.text('Ungrouped Dana'));
      await settings.click(tester, find.text('Find Pi'));
      expect(pi.target, surferB);
      expect(find.text('Connected for Ungrouped Dana'), findsOneWidget);
      await settings.click(tester, find.text('Continue'));
      await settings.click(tester, find.text('Finish equipment setup'));
      await settings.click(tester, find.text('I understand — save equipment'));
      expect(find.text('AeroVision · Home'), findsOneWidget);
      expect(find.text('Setup complete for Ungrouped Dana.'), findsOneWidget);
      expect(find.text('Recording'), findsNothing);
      expect(find.text('Paused'), findsNothing);
      await tester.pumpWidget(const SizedBox());
    },
  );
}
