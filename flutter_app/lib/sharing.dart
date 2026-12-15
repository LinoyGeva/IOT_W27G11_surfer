import 'dart:async';

import 'package:collection/collection.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'ui.dart';
import 'unsaved_changes.dart'
    if (dart.library.js_interop) 'unsaved_changes_web.dart';

Future<bool> editSessionSharing(
  BuildContext context,
  DashboardApi api,
  String id,
) async =>
    await showDialog<bool>(
      context: context,
      barrierDismissible: false,
      builder: (_) => SessionSharingDialog(api: api, sessionId: id),
    ) ??
    false;

class SessionSharingDialog extends StatefulWidget {
  const SessionSharingDialog({
    super.key,
    required this.api,
    required this.sessionId,
  });
  final DashboardApi api;
  final String sessionId;
  @override
  State<SessionSharingDialog> createState() => _SessionSharingDialogState();
}

class _SessionSharingDialogState extends State<SessionSharingDialog> {
  Json? saved;
  List<Json> groups = [];
  List<String> selected = [];
  bool loading = true,
      busy = false,
      conflict = false,
      allowPop = false,
      closing = false;
  String? error;
  bool get dirty =>
      saved != null &&
      !const DeepCollectionEquality.unordered().equals(
        selected,
        saved!['group_ids'],
      );
  @override
  void initState() {
    super.initState();
    unawaited(load());
  }

  void update(VoidCallback change) {
    if (!mounted) return;
    setState(change);
    setUnsavedChanges(dirty, owner: this);
  }

  @override
  void dispose() {
    setUnsavedChanges(false, owner: this);
    super.dispose();
  }

  Future<void> load() async {
    update(() {
      loading = true;
      error = null;
    });
    try {
      final state = await widget.api.request(
        'GET',
        '/sessions/${widget.sessionId}/sharing',
      );
      final memberships = await widget.api.list('/groups');
      update(() {
        saved = state;
        selected = [...(state['group_ids'] as List).cast<String>()];
        groups = memberships
            .where(
              (row) => row['membership']['membership_status'] == 'approved',
            )
            .map((row) => row['group'] as Json)
            .toList();
        conflict = false;
      });
    } catch (failure) {
      update(() => error = failure.toString());
    } finally {
      update(() => loading = false);
    }
  }

  Future<void> close([bool success = false]) async {
    if (busy || closing) return;
    closing = true;
    if (!success &&
        dirty &&
        !await confirm(
          context,
          'Discard sharing changes?',
          'The saved group list will stay unchanged.',
        )) {
      closing = false;
      return;
    }
    if (!mounted) return;
    update(() => allowPop = true);
    await WidgetsBinding.instance.endOfFrame;
    if (mounted) Navigator.pop(context, success);
  }

  Future<void> save([int? revision]) async {
    update(() {
      busy = true;
      error = null;
    });
    try {
      final result = await widget.api.request(
        'PUT',
        '/sessions/${widget.sessionId}/sharing',
        {
          'group_ids': [...selected]..sort(),
          'expected_revision': revision ?? saved!['sharing_revision'],
        },
      );
      if (!mounted) return;
      update(() {
        saved = result;
        busy = false;
      });
      await close(true);
    } catch (failure) {
      update(() {
        error = failure.toString();
        conflict = failure is ApiException && failure.status == 409;
      });
    } finally {
      update(() => busy = false);
    }
  }

  Future<void> review() async {
    update(() => busy = true);
    try {
      final latest = await widget.api.request(
        'GET',
        '/sessions/${widget.sessionId}/sharing',
      );
      if (!mounted) return;
      String names(List ids) => ids.isEmpty
          ? 'No peer groups'
          : ids
                .map(
                  (id) =>
                      groups.firstWhereOrNull(
                        (g) => g['group_id'] == id,
                      )?['group_name'] ??
                      id,
                )
                .join(', ');
      final accepted = await confirm(
        context,
        'Review sharing conflict',
        'Saved: ${names(latest['group_ids'] as List)}\nYour draft: ${names(selected)}\nReplace the saved list with your draft?',
      );
      if (!mounted) return;
      update(() => busy = false);
      if (accepted) await save(latest['sharing_revision'] as int);
    } catch (failure) {
      update(() => error = failure.toString());
    } finally {
      update(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: allowPop || !busy && !dirty,
    onPopInvokedWithResult: (didPop, _) {
      if (!didPop) unawaited(close());
    },
    child: AlertDialog(
      title: const Text('Group sharing'),
      content: SizedBox(
        width: 480,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Coaches in your approved groups already have access. This list controls peer surfer sharing.',
              ),
              const SizedBox(height: 8),
              Text(
                saved?['ended_at'] == null
                    ? 'Peer access begins after the recording ends. Open-session telemetry remains private to surfers.'
                    : 'An empty list means no peer sharing.',
              ),
              if (loading) const LinearProgressIndicator(),
              if (error != null) ErrorNotice(error!),
              if (!loading && saved == null)
                TextButton(onPressed: load, child: const Text('Retry')),
              for (final group in groups)
                CheckboxListTile(
                  contentPadding: EdgeInsets.zero,
                  title: Text(group['group_name'] as String),
                  value: selected.contains(group['group_id']),
                  onChanged: busy || loading
                      ? null
                      : (value) => update(() {
                          value!
                              ? selected.add(group['group_id'] as String)
                              : selected.remove(group['group_id']);
                          conflict = false;
                        }),
                ),
              if (!loading && saved != null && groups.isEmpty)
                const Text(
                  'No approved groups. You can keep this session unshared.',
                ),
              if (conflict)
                Wrap(
                  spacing: 8,
                  children: [
                    TextButton(
                      onPressed: busy ? null : load,
                      child: const Text('Reload saved version'),
                    ),
                    OutlinedButton(
                      onPressed: busy ? null : review,
                      child: const Text('Review and retry'),
                    ),
                  ],
                ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(onPressed: busy ? null : close, child: const Text('Cancel')),
        FilledButton(
          onPressed: busy || loading || saved == null || !dirty ? null : save,
          child: Text(busy ? 'Saving…' : 'Save sharing'),
        ),
      ],
    ),
  );
}

class OwnedSharingPage extends StatefulWidget {
  const OwnedSharingPage({
    super.key,
    required this.api,
    required this.timezone,
  });
  final DashboardApi api;
  final String timezone;
  @override
  State<OwnedSharingPage> createState() => _OwnedSharingPageState();
}

class _OwnedSharingPageState extends State<OwnedSharingPage> {
  List<Json> sessions = [];
  String? next, error;
  bool loading = false;
  @override
  void initState() {
    super.initState();
    unawaited(load());
  }

  Future<void> load({bool more = false}) async {
    if (loading) return;
    setState(() => loading = true);
    try {
      final result = await widget.api.request(
        'GET',
        '/sharing/sessions${more && next != null ? '?cursor=${Uri.encodeQueryComponent(next!)}' : ''}',
      );
      if (!mounted) return;
      setState(() {
        sessions = [
          if (more) ...sessions,
          ...(result['items'] as List).cast<Json>(),
        ];
        next = result['next_cursor'] as String?;
        error = null;
      });
    } catch (failure) {
      if (mounted) setState(() => error = failure.toString());
    } finally {
      if (mounted) setState(() => loading = false);
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: const Text('Owned session sharing')),
    body: ListView(
      padding: const EdgeInsets.all(20),
      children: [
        const Text(
          'Manage your open and completed sessions. This does not enable surfer access to live telemetry.',
        ),
        Align(
          alignment: Alignment.centerLeft,
          child: TextButton.icon(
            onPressed: loading ? null : load,
            icon: const Icon(Icons.refresh),
            label: const Text('Refresh sessions'),
          ),
        ),
        if (loading) const LinearProgressIndicator(),
        if (error != null) ErrorNotice(error!),
        for (final session in sessions)
          Card(
            child: ListTile(
              title: Text(session['display_name'] as String? ?? 'Session'),
              subtitle: Text(
                '${formatTime(session['started_at'] as String, widget.timezone)}\n${session['ended_at'] == null ? 'Recording open' : 'Recording completed'}',
              ),
              isThreeLine: true,
              trailing: TextButton(
                onPressed: () => editSessionSharing(
                  context,
                  widget.api,
                  session['session_id'] as String,
                ),
                child: const Text('Group sharing'),
              ),
            ),
          ),
        if (!loading && sessions.isEmpty && error == null)
          const Text('No owned sessions yet.'),
        if (next != null)
          TextButton(
            onPressed: loading ? null : () => load(more: true),
            child: const Text('Load more sessions'),
          ),
      ],
    ),
  );
}

class BulkSharingPanel extends StatefulWidget {
  const BulkSharingPanel({
    super.key,
    required this.api,
    required this.groupIds,
    this.active = true,
    this.enabled = true,
  });
  final DashboardApi api;
  final List<String> groupIds;
  final bool active, enabled;
  @override
  State<BulkSharingPanel> createState() => _BulkSharingPanelState();
}

class _BulkSharingPanelState extends State<BulkSharingPanel> {
  List<Json> jobs = [];
  Json? pending;
  String? error;
  bool busy = false, fetching = false;
  int generation = 0;
  Timer? timer;
  @override
  void initState() {
    super.initState();
    if (widget.active) unawaited(refresh());
  }

  @override
  void didUpdateWidget(covariant BulkSharingPanel old) {
    super.didUpdateWidget(old);
    if (old.active != widget.active) {
      timer?.cancel();
      if (widget.active) unawaited(refresh());
    }
  }

  @override
  void dispose() {
    timer?.cancel();
    super.dispose();
  }

  bool get running =>
      jobs.any((job) => ['pending', 'running'].contains(job['status']));
  Future<void> refresh({bool force = false}) async {
    if (fetching && !force || !widget.active) return;
    final request = ++generation;
    fetching = true;
    try {
      final result = await widget.api.request('GET', '/sharing-jobs');
      if (mounted && request == generation) {
        setState(() {
          jobs = (result['items'] as List).cast<Json>();
          error = null;
        });
      }
    } catch (failure) {
      if (mounted && request == generation) {
        setState(() => error = failure.toString());
      }
    } finally {
      if (request == generation) {
        fetching = false;
        timer?.cancel();
        if (mounted && widget.active && running) {
          timer = Timer(const Duration(seconds: 2), () => unawaited(refresh()));
        }
      }
    }
  }

  Future<void> apply() async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      if (pending == null) {
        final preview = await widget.api.request(
          'POST',
          '/sharing-defaults/apply-existing/preview',
          {
            'group_ids': [...widget.groupIds]..sort(),
          },
        );
        if (!mounted) return;
        final names = (preview['groups'] as List)
            .map((group) => group['group_name'])
            .join(', ');
        if (preview['session_count'] == 0) {
          setState(
            () => error =
                'No completed sessions to update. Open sessions are excluded.',
          );
          return;
        }
        final agreed = await confirm(
          context,
          'Replace sharing on ${preview['session_count']} completed sessions?',
          'Groups: ${names.isEmpty ? 'None — remove all peer sharing' : names}\nThis replaces custom per-session lists. Open sessions are excluded. New-session defaults are not saved by this action. Sessions edited after confirmation will be skipped.',
        );
        if (!mounted || !agreed) return;
        pending = {
          'group_ids': preview['group_ids'],
          'preview_token': preview['preview_token'],
          'idempotency_key': preview['idempotency_key'],
        };
      }
      final job = await widget.api.request(
        'POST',
        '/sharing-defaults/apply-existing',
        pending,
      );
      if (!mounted) return;
      setState(() {
        pending = null;
        jobs = [job, ...jobs.where((row) => row['job_id'] != job['job_id'])];
      });
      await refresh(force: true);
    } catch (failure) {
      if (mounted) {
        setState(() {
          error = failure.toString();
          if (failure is ApiException &&
              failure.status >= 400 &&
              failure.status < 500) {
            pending = null;
          }
        });
      }
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => Column(
    crossAxisAlignment: CrossAxisAlignment.start,
    children: [
      const SizedBox(height: 16),
      const Text(
        'Apply the current group selection to completed sessions. Custom lists will be replaced; new-session defaults stay unchanged until saved separately.',
      ),
      Wrap(
        spacing: 8,
        children: [
          OutlinedButton(
            onPressed: busy || running && pending == null || !widget.enabled
                ? null
                : apply,
            child: Text(
              pending == null
                  ? 'Apply to all existing completed sessions'
                  : 'Retry submitted update',
            ),
          ),
          TextButton(
            onPressed: busy ? null : refresh,
            child: const Text('Refresh sharing jobs'),
          ),
        ],
      ),
      if (error != null) ErrorNotice(error!),
      for (final job in jobs)
        ListTile(
          contentPadding: EdgeInsets.zero,
          title: Text(
            {
                  'pending': 'Queued',
                  'running': 'Updating',
                  'completed': 'Completed',
                  'blocked': 'Stopped',
                }[job['status']] ??
                'Sharing update',
          ),
          subtitle: Text(
            '${job['updated']} updated · ${job['skipped']} skipped · ${job['processed']}/${job['session_count']} processed${job['message'] == null ? '' : '\n${job['message']}'}${job['skipped'] == 0 ? '' : '\nSkipped sessions changed since preview. Review a new bulk request to include them.'}',
          ),
        ),
    ],
  );
}
