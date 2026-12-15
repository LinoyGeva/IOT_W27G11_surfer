import 'dart:async';

import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:material_ui/material_ui.dart';
import 'package:aerovision_dashboard/api.dart';
import 'package:aerovision_dashboard/preferences.dart';
import 'package:aerovision_dashboard/sharing.dart';

class FakeAuth extends Fake implements FirebaseAuth {}

class SharingApi extends DashboardApi {
  SharingApi() : super(FakeAuth());
  List<String> selected = ['north'];
  int revision = 0;
  bool conflict = false, offline = false;
  bool open = false;
  Completer<Json>? delayedJobs;
  List<Json> writes = [], previews = [], jobs = [];
  Json state() => {
    'session_id': 'session',
    'group_ids': [...selected],
    'sharing_revision': revision,
    'ended_at': open ? null : '2026-12-12T09:00:00Z',
  };
  @override
  Future<List<Json>> list(String path) async => [
    for (final id in ['north', 'south', 'pending'])
      {
        'group': {'group_id': id, 'group_name': 'Synthetic $id'},
        'membership': {
          'membership_status': id == 'pending' ? 'pending' : 'approved',
        },
      },
  ];
  @override
  Future<Json> request(String method, String path, [Json? body]) async {
    if (path == '/sharing-jobs') {
      if (delayedJobs != null) {
        final waiting = delayedJobs!;
        delayedJobs = null;
        return waiting.future;
      }
      return {
        'items': copyJson({'items': jobs})['items'],
      };
    }
    if (path == '/sharing/sessions') {
      return {
        'items': [
          {
            'session_id': 'session',
            'display_name': 'Synthetic open recording',
            'started_at': '2026-12-12T08:00:00Z',
            'ended_at': null,
          },
        ],
        'next_cursor': null,
      };
    }
    if (path.endsWith('/sharing')) {
      if (method == 'GET') return state();
      writes.add(copyJson(body!));
      if (conflict || body['expected_revision'] != revision) {
        throw const ApiException(
          'Sharing changed.',
          status: 409,
          code: 'SHARING_CONFLICT',
        );
      }
      selected = (body['group_ids'] as List).cast<String>();
      revision++;
      return state();
    }
    if (path.endsWith('/preview')) {
      previews.add(copyJson(body!));
      return {
        'group_ids': body['group_ids'],
        'groups': [
          for (final id in body['group_ids'] as List)
            {'group_id': id, 'group_name': 'Synthetic $id'},
        ],
        'session_count': 2,
        'preview_token': 'a' * 64,
        'idempotency_key': '00000000-0000-4000-8000-000000000001',
      };
    }
    if (path == '/sharing-defaults/apply-existing') {
      writes.add(copyJson(body!));
      if (jobs.isEmpty) {
        jobs.add({
          'job_id': 'job',
          'status': 'pending',
          'updated': 0,
          'skipped': 0,
          'processed': 0,
          'session_count': 2,
          'message': null,
        });
      }
      if (offline) {
        throw const ApiException('Synthetic connection interrupted.');
      }
      return copyJson(jobs.single);
    }
    throw StateError('$method $path');
  }
}

Future<void> mountDialog(WidgetTester tester, SharingApi api) async {
  addTearDown(api.dispose);
  await tester.pumpWidget(
    MaterialApp(
      home: Scaffold(
        body: Builder(
          builder: (context) => TextButton(
            onPressed: () => editSessionSharing(context, api, 'session'),
            child: const Text('Open sharing'),
          ),
        ),
      ),
    ),
  );
  await tester.tap(find.text('Open sharing'));
  await tester.pumpAndSettle();
}

Future<void> click(WidgetTester tester, String text) async {
  await tester.ensureVisible(find.text(text));
  await tester.tap(find.text(text));
  await tester.pumpAndSettle();
}

void main() {
  testWidgets(
    'sharing lists only approved groups and empty-list saves persist before closing',
    (tester) async {
      final api = SharingApi();
      await mountDialog(tester, api);
      expect(find.text('Synthetic pending'), findsNothing);
      expect(
        find.textContaining(
          'Coaches in your approved groups already have access',
        ),
        findsOneWidget,
      );
      await tester.tap(find.text('Synthetic north'));
      await tester.pump();
      await click(tester, 'Save sharing');
      expect(api.selected, isEmpty);
      expect(api.revision, 1);
      expect(find.text('Group sharing'), findsNothing);
    },
  );
  testWidgets(
    'Cancel confirms draft discard and leaves saved access unchanged',
    (tester) async {
      final api = SharingApi();
      await mountDialog(tester, api);
      await tester.tap(find.text('Synthetic south'));
      await tester.pump();
      await tester.tap(find.text('Cancel'));
      await tester.pumpAndSettle();
      expect(find.text('Discard sharing changes?'), findsOneWidget);
      await tester.tap(find.text('Confirm'));
      await tester.pumpAndSettle();
      expect(api.selected, ['north']);
      expect(api.writes, isEmpty);
    },
  );
  testWidgets(
    'conflicts preserve the draft and explicit reviewed retry uses the latest revision',
    (tester) async {
      final api = SharingApi()..conflict = true;
      await mountDialog(tester, api);
      await tester.tap(find.text('Synthetic south'));
      await tester.pump();
      await click(tester, 'Save sharing');
      expect(find.text('Sharing changed.'), findsOneWidget);
      api.conflict = false;
      api.revision = 4;
      await click(tester, 'Review and retry');
      expect(find.text('Review sharing conflict'), findsOneWidget);
      await click(tester, 'Confirm');
      expect(api.writes.last['expected_revision'], 4);
      expect(api.selected, ['north', 'south']);
    },
  );
  testWidgets('Reload saved version discards a conflicting draft', (
    tester,
  ) async {
    final api = SharingApi()..conflict = true;
    await mountDialog(tester, api);
    await tester.tap(find.text('Synthetic south'));
    await tester.pump();
    await click(tester, 'Save sharing');
    api.selected = [];
    api.revision = 2;
    await click(tester, 'Reload saved version');
    expect(
      tester
          .widget<CheckboxListTile>(
            find.widgetWithText(CheckboxListTile, 'Synthetic south'),
          )
          .value,
      false,
    );
    await click(tester, 'Cancel');
    expect(api.writes.length, 1);
  });
  testWidgets(
    'open recordings can be configured without claiming live peer access',
    (tester) async {
      final api = SharingApi()..open = true;
      await mountDialog(tester, api);
      expect(
        find.textContaining('Peer access begins after the recording ends.'),
        findsOneWidget,
      );
      await click(tester, 'Cancel');
    },
  );
  for (final width in [390.0, 1400.0]) {
    testWidgets('owned open-session sharing list fits width $width', (
      tester,
    ) async {
      tester.view.physicalSize = Size(width, 900);
      tester.view.devicePixelRatio = 1;
      addTearDown(tester.view.resetPhysicalSize);
      addTearDown(tester.view.resetDevicePixelRatio);
      final api = SharingApi();
      addTearDown(api.dispose);
      await tester.pumpWidget(
        MaterialApp(
          home: OwnedSharingPage(api: api, timezone: 'UTC'),
        ),
      );
      await tester.pumpAndSettle();
      expect(
        find.text('Recording open', findRichText: true),
        findsNothing,
      ); // State is included alongside the original start time.
      expect(find.textContaining('Recording open'), findsOneWidget);
      expect(find.text('Group sharing'), findsOneWidget);
      expect(tester.takeException(), null);
    });
  }
  testWidgets(
    'bulk cancel never submits; confirmation shows count, groups and exclusions',
    (tester) async {
      final api = SharingApi();
      addTearDown(api.dispose);
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: BulkSharingPanel(api: api, groupIds: const ['south']),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await click(tester, 'Apply to all existing completed sessions');
      expect(
        find.text('Replace sharing on 2 completed sessions?'),
        findsOneWidget,
      );
      expect(
        find.textContaining('Open sessions are excluded.'),
        findsOneWidget,
      );
      await click(tester, 'Cancel');
      expect(api.writes, isEmpty);
      await click(tester, 'Apply to all existing completed sessions');
      await click(tester, 'Confirm');
      expect(api.writes.single['group_ids'], ['south']);
      expect(find.text('Queued'), findsOneWidget);
      expect(find.text('Completed'), findsNothing);
      api.jobs.single.addAll({
        'status': 'completed',
        'processed': 2,
        'updated': 1,
        'skipped': 1,
      });
      await click(tester, 'Refresh sharing jobs');
      expect(
        find.textContaining('1 updated · 1 skipped · 2/2 processed'),
        findsOneWidget,
      );
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets(
    'lost bulk response retries the exact approved request and idempotency key',
    (tester) async {
      final api = SharingApi()..offline = true;
      addTearDown(api.dispose);
      await tester.pumpWidget(
        MaterialApp(
          home: Scaffold(
            body: BulkSharingPanel(api: api, groupIds: const []),
          ),
        ),
      );
      await tester.pumpAndSettle();
      await click(tester, 'Apply to all existing completed sessions');
      expect(
        find.textContaining('None — remove all peer sharing'),
        findsOneWidget,
      );
      await click(tester, 'Confirm');
      expect(find.text('Retry submitted update'), findsOneWidget);
      api.offline = false;
      await click(tester, 'Retry submitted update');
      expect(api.writes.length, 2);
      expect(api.writes[0], api.writes[1]);
      expect(api.previews.length, 1);
      expect(api.jobs.length, 1);
      await tester.pumpWidget(const SizedBox());
    },
  );
  testWidgets('an older job-list response cannot erase a newly submitted job', (
    tester,
  ) async {
    final delayed = Completer<Json>(), api = SharingApi();
    api.delayedJobs = delayed;
    addTearDown(api.dispose);
    await tester.pumpWidget(
      MaterialApp(
        home: Scaffold(
          body: BulkSharingPanel(api: api, groupIds: const []),
        ),
      ),
    );
    await tester.pump();
    await click(tester, 'Apply to all existing completed sessions');
    await click(tester, 'Confirm');
    expect(find.text('Queued'), findsOneWidget);
    delayed.complete({'items': <Json>[]});
    await tester.pump();
    expect(find.text('Queued'), findsOneWidget);
    await tester.pumpWidget(const SizedBox());
  });
}
