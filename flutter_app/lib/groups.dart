import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'accounts.dart';
import 'ui.dart';

class GroupsPage extends StatefulWidget {
  const GroupsPage({
    super.key,
    required this.api,
    required this.me,
    required this.refreshProfile,
    required this.signOut,
    this.embedded = false,
    this.managementOnly = false,
  });
  final DashboardApi api;
  final bool embedded, managementOnly;
  final Json me;
  final Future<void> Function() refreshProfile, signOut;
  @override
  State<GroupsPage> createState() => _GroupsPageState();
}

class _GroupsPageState extends State<GroupsPage> {
  List<Json> groups = [];
  String? error, notice;
  bool loading = true;
  int generation = 0;
  StreamSubscription<void>? subscription;
  Json get user => widget.me['user'] as Json;
  bool get verified => widget.me['email_verified'] == true;

  @override
  void initState() {
    super.initState();
    unawaited(load());
    subscription = widget.api.changes.listen(
      (_) => unawaited(load()),
      onError: (_) {},
    );
    final invitation = Uri.base.queryParameters['invite'];
    if (invitation != null && !widget.managementOnly) {
      WidgetsBinding.instance.addPostFrameCallback((_) {
        if (mounted) join(invitation);
      });
    }
  }

  @override
  void dispose() {
    generation++;
    unawaited(subscription?.cancel());
    super.dispose();
  }

  Future<void> load() async {
    final current = ++generation;
    try {
      final result = await widget.api.list('/groups');
      if (mounted && current == generation) {
        setState(() {
          groups = widget.managementOnly
              ? result
                    .where(
                      (entry) =>
                          entry['membership']['membership_status'] ==
                              'approved' &&
                          entry['group']['head_coach_user_id'] ==
                              user['user_id'],
                    )
                    .toList()
              : result;
          error = null;
          loading = false;
        });
      }
    } catch (failure) {
      if (mounted && current == generation) {
        setState(() {
          loading = false;
          error = accountError(failure);
          groups = [];
        });
      }
    }
  }

  Future<void> join([String initial = '']) async {
    await showDialog<void>(
      context: context,
      builder: (_) =>
          JoinDialog(api: widget.api, initial: initial, verified: verified),
    );
    if (mounted) await load();
  }

  Future<void> withdraw(Json entry) async {
    if (!await confirm(
      context,
      'Cancel request?',
      'Withdraw your pending membership request for ${entry['group']['group_name']}?',
    )) {
      return;
    }
    try {
      await widget.api.request(
        'DELETE',
        '/groups/${entry['group']['group_id']}/requests/me',
        {'expected_revision': entry['membership']['revision']},
      );
      await load();
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    }
  }

  Future<void> resendVerification() async {
    try {
      await widget.api.auth.currentUser!.sendEmailVerification();
      if (mounted) {
        setState(
          () => notice = 'Verification email sent. Open the link, then choose “I have verified”.',
        );
      }
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    }
  }

  Future<void> checkVerification() async {
    try {
      await widget.api.auth.currentUser!.reload();
      await widget.api.auth.currentUser!.getIdToken(true);
      await widget.refreshProfile();
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    }
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: widget.embedded
        ? null
        : AppBar(
            title: const Text('AeroVision'),
            actions: [
              IconButton(
                tooltip: 'Profile',
                icon: const Icon(Icons.person_outline),
                onPressed: () => showDialog<void>(
                  context: context,
                  builder: (_) => InputDialog(
                    title: 'Profile',
                    label: 'Display name',
                    initial: user['display_name'] as String,
                    maxLength: 80,
                    description:
                        '${widget.me['email']}\nAccount role: ${user['user_type']}\nEmail and role are read-only.',
                    save: (name) async {
                      await widget.api.request('PATCH', '/me', {
                        'display_name': name,
                      });
                      await widget.refreshProfile();
                    },
                  ),
                ),
              ),
              IconButton(
                tooltip: 'Sign out',
                onPressed: widget.signOut,
                icon: const Icon(Icons.logout),
              ),
              const SizedBox(width: 8),
            ],
          ),
    body: Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 1040),
        child: ListView(
          padding: const EdgeInsets.all(24),
          children: [
            Text(
              'Your groups',
              style: Theme.of(context).textTheme.headlineLarge,
            ),
            const SizedBox(height: 8),
            Text(
              'Welcome, ${user['display_name']}. Manage your training connections here.',
            ),
            const SizedBox(height: 12),
            ValueListenableBuilder<String>(
              valueListenable: widget.api.connection,
              builder: (_, value, _) => Text(
                'Updates: $value',
                style: Theme.of(context).textTheme.bodySmall,
              ),
            ),
            if (!verified)
              Card(
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      const Text(
                        'Verify your email to request membership or create a group.',
                      ),
                      Wrap(
                        spacing: 8,
                        children: [
                          TextButton(
                            onPressed: resendVerification,
                            child: const Text('Send verification email'),
                          ),
                          TextButton(
                            onPressed: checkVerification,
                            child: const Text('I have verified'),
                          ),
                        ],
                      ),
                    ],
                  ),
                ),
              ),
            if (notice != null)
              Padding(
                padding: const EdgeInsets.symmetric(vertical: 12),
                child: Text(notice!),
              ),
            if (error != null) ErrorNotice(error!, retry: load),
            const SizedBox(height: 20),
            Wrap(
              spacing: 12,
              runSpacing: 8,
              children: [
                FilledButton.icon(
                  onPressed: () => join(),
                  icon: const Icon(Icons.group_add_outlined),
                  label: const Text('Join a group'),
                ),
                if (user['user_type'] != 'surfer')
                  OutlinedButton.icon(
                    onPressed: verified
                        ? () => showDialog<void>(
                            context: context,
                            builder: (_) => InputDialog(
                              title: 'Create a group',
                              label: 'Group name',
                              save: (name) async {
                                await widget.api.request('POST', '/groups', {
                                  'group_name': name,
                                });
                                await load();
                              },
                            ),
                          )
                        : null,
                    icon: const Icon(Icons.add),
                    label: const Text('Create group'),
                  ),
                IconButton(
                  tooltip: 'Refresh groups',
                  onPressed: load,
                  icon: const Icon(Icons.refresh),
                ),
              ],
            ),
            const SizedBox(height: 24),
            if (loading) const Center(child: CircularProgressIndicator()),
            if (!loading && groups.isEmpty && error == null)
              const Card(
                child: Padding(
                  padding: EdgeInsets.all(28),
                  child: Text(
                    'No groups yet. Join with an invitation, or create a group as a coach.',
                  ),
                ),
              ),
            ...groups.map((entry) {
              final group = entry['group'] as Json;
              final member = entry['membership'] as Json;
              final status = member['membership_status'];
              final head = group['head_coach_user_id'] == user['user_id'];
              return Card(
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        group['group_name'] as String,
                        style: Theme.of(context).textTheme.titleLarge,
                      ),
                      const SizedBox(height: 8),
                      Text(
                        '${head ? 'Head Coach' : member['user_type']} · $status',
                      ),
                      const SizedBox(height: 8),
                      if (status == 'approved')
                        TextButton(
                          onPressed: () async {
                            await Navigator.of(context).push(
                              MaterialPageRoute<void>(
                                builder: (_) => GroupPage(
                                  api: widget.api,
                                  user: user,
                                  initial: entry,
                                ),
                              ),
                            );
                            if (mounted) await load();
                          },
                          child: const Text('Open group'),
                        ),
                      if (status == 'pending')
                        TextButton(
                          onPressed: () => withdraw(entry),
                          child: const Text('Cancel request'),
                        ),
                      if (status == 'rejected' || status == 'removed')
                        const Text(
                          'You can request membership again using a current invitation.',
                        ),
                    ],
                  ),
                ),
              );
            }),
          ],
        ),
      ),
    ),
  );
}

class JoinDialog extends StatefulWidget {
  const JoinDialog({
    super.key,
    required this.api,
    required this.initial,
    required this.verified,
  });
  final DashboardApi api;
  final String initial;
  final bool verified;
  @override
  State<JoinDialog> createState() => _JoinDialogState();
}

class _JoinDialogState extends State<JoinDialog> {
  late final token = TextEditingController(text: widget.initial);
  Json? preview;
  String? error;
  String? previewToken;
  bool consent = false, busy = false;
  @override
  void dispose() {
    token.dispose();
    super.dispose();
  }

  Future<void> run(bool submit) async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      if (submit) {
        await widget.api.request(
          'POST',
          '/groups/${preview!['group_id']}/requests',
          {'invitation_token': previewToken, 'consent': consent},
        );
        if (mounted) Navigator.pop(context);
      } else {
        final value = token.text.trim();
        final code = Uri.tryParse(value)?.queryParameters['invite'] ?? value;
        final result = await widget.api.request(
          'POST',
          '/groups/join-preview',
          {'invitation_token': code},
        );
        if (mounted) {
          setState(() {
            preview = result;
            previewToken = code;
            consent = false;
          });
        }
      }
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !busy,
    child: AlertDialog(
      title: const Text('Join a group'),
      content: SizedBox(
        width: 440,
        child: SingleChildScrollView(
          child: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              TextField(
                controller: token,
                decoration: const InputDecoration(
                  labelText: 'Invitation code or link',
                ),
                enabled: !busy,
                onChanged: (_) => setState(() {
                  preview = null;
                  consent = false;
                }),
              ),
              if (preview != null) ...[
                const SizedBox(height: 20),
                Text(
                  preview!['group_name'] as String,
                  style: Theme.of(context).textTheme.titleLarge,
                ),
                Text('Head Coach: ${preview!['head_coach_name']}'),
                const SizedBox(height: 16),
                const Text(
                  'Approval lets coaches in this group view your existing and future sessions. Other surfers only see completed sessions you explicitly share. Leaving revokes the access this group provides.',
                ),
                CheckboxListTile(
                  contentPadding: EdgeInsets.zero,
                  value: consent,
                  onChanged: busy
                      ? null
                      : (value) => setState(() => consent = value!),
                  title: const Text('I agree to this access policy'),
                ),
                if (!widget.verified)
                  const Text(
                    'Verify your email before submitting this request.',
                  ),
              ],
              if (error != null)
                Padding(
                  padding: const EdgeInsets.only(top: 12),
                  child: Text(
                    error!,
                    style: TextStyle(
                      color: Theme.of(context).colorScheme.error,
                    ),
                  ),
                ),
            ],
          ),
        ),
      ),
      actions: [
        TextButton(
          onPressed: busy ? null : () => Navigator.pop(context),
          child: const Text('Cancel'),
        ),
        if (preview == null)
          FilledButton(
            onPressed: busy ? null : () => run(false),
            child: const Text('Preview group'),
          ),
        if (preview != null)
          FilledButton(
            onPressed: busy || !consent || !widget.verified
                ? null
                : () => run(true),
            child: Text(busy ? 'Submitting…' : 'Request membership'),
          ),
      ],
    ),
  );
}

class GroupPage extends StatefulWidget {
  const GroupPage({
    super.key,
    required this.api,
    required this.user,
    required this.initial,
  });
  final DashboardApi api;
  final Json user, initial;
  @override
  State<GroupPage> createState() => _GroupPageState();
}

class _GroupPageState extends State<GroupPage> {
  late Json entry = widget.initial;
  List<Json> members = [], requests = [];
  StreamSubscription<void>? subscription;
  bool loading = true, busy = false, revoked = false;
  String? error;
  int generation = 0;
  Json get group => entry['group'] as Json;
  bool get head => group['head_coach_user_id'] == widget.user['user_id'];
  String get path => '/groups/${group['group_id']}';
  @override
  void initState() {
    super.initState();
    unawaited(load());
    subscription = widget.api.changes.listen(
      (_) => unawaited(load()),
      onError: (_) {},
    );
  }

  @override
  void dispose() {
    generation++;
    unawaited(subscription?.cancel());
    super.dispose();
  }

  Future<void> load() async {
    final current = ++generation;
    try {
      final entries = await widget.api.list('/groups');
      final matching = entries.where(
        (item) =>
            item['group']['group_id'] == group['group_id'] &&
            item['membership']['membership_status'] == 'approved',
      );
      if (matching.isEmpty) {
        throw const ApiException(
          'You no longer have access to this group.',
          status: 404,
        );
      }
      final fresh = matching.first;
      final newMembers = await widget.api.list('$path/members');
      final newRequests =
          fresh['group']['head_coach_user_id'] == widget.user['user_id']
          ? await widget.api.list('$path/requests')
          : <Json>[];
      if (mounted && current == generation) {
        setState(() {
          entry = fresh;
          members = newMembers;
          requests = newRequests;
          error = null;
          loading = false;
          revoked = false;
        });
      }
    } catch (failure) {
      if (mounted && current == generation) {
        setState(() {
          members = [];
          requests = [];
          loading = false;
          error = accountError(failure);
          revoked =
              failure is ApiException &&
              (failure.status == 404 || failure.status == 401);
        });
      }
    }
  }

  Future<void> perform(Future<void> Function() operation) async {
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await operation();
      await load();
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  Future<void> review(Json member, String action) async {
    if (!await confirm(
      context,
      '${action[0].toUpperCase()}${action.substring(1)} member?',
      '$action ${member['display_name']} in ${group['group_name']}? Removing membership revokes the access it provides.',
    )) {
      return;
    }
    await perform(() async {
      await widget.api.request('PATCH', '$path/members/${member['user_id']}', {
        'action': action,
        'expected_revision': member['revision'],
      });
    });
  }

  Future<void> copyInvite() async {
    await perform(() async {
      final invitation = await widget.api.request('POST', '$path/invite', {});
      if (!mounted) return;
      final link = Uri.base
          .replace(
            queryParameters: {
              'invite': invitation['invitation_token'] as String,
            },
          )
          .toString();
      await showDialog<void>(
        context: context,
        builder: (context) => AlertDialog(
          title: const Text('Group invitation'),
          content: Column(
            mainAxisSize: MainAxisSize.min,
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Text(
                'Valid for 24 hours. Joining still requires approval.',
              ),
              const SizedBox(height: 12),
              SelectableText(invitation['invitation_token'] as String),
            ],
          ),
          actions: [
            TextButton(
              onPressed: () async {
                await Clipboard.setData(ClipboardData(text: link));
                if (context.mounted) Navigator.pop(context);
              },
              child: const Text('Copy invitation link'),
            ),
            FilledButton(
              onPressed: () async {
                await Clipboard.setData(
                  ClipboardData(text: invitation['invitation_token'] as String),
                );
                if (context.mounted) Navigator.pop(context);
              },
              child: const Text('Copy code'),
            ),
          ],
        ),
      );
    });
  }

  Future<void> transfer() async {
    final coaches = members
        .where(
          (member) =>
              member['user_type'] == 'coach' &&
              member['user_id'] != widget.user['user_id'],
        )
        .toList();
    final target = await showDialog<Json>(
      context: context,
      builder: (context) => SimpleDialog(
        title: const Text('Transfer Head Coach'),
        children: [
          if (coaches.isEmpty)
            const Padding(
              padding: EdgeInsets.all(24),
              child: Text(
                'Approve another coach before transferring responsibility.',
              ),
            ),
          ...coaches.map(
            (member) => SimpleDialogOption(
              onPressed: () => Navigator.pop(context, member),
              child: Text(member['display_name'] as String),
            ),
          ),
        ],
      ),
    );
    if (target == null || !mounted) return;
    if (!await confirm(
      context,
      'Transfer responsibility?',
      '${target['display_name']} will manage this group. You will remain an ordinary coach.',
    )) {
      return;
    }
    await perform(() async {
      await widget.api.request('POST', '$path/head-coach-transfer', {
        'new_head_coach_user_id': target['user_id'],
      });
    });
  }

  Future<void> leave() async {
    if (!await confirm(
      context,
      'Leave this group?',
      'This revokes the access this membership provides and removes this group from your sharing choices. Your sessions are kept.',
    )) {
      return;
    }
    await perform(() async {
      await widget.api.request('POST', '$path/leave', {
        'expected_revision': entry['membership']['revision'],
      });
    });
  }

  @override
  Widget build(BuildContext context) => Scaffold(
    appBar: AppBar(title: Text(group['group_name'] as String)),
    body: Center(
      child: ConstrainedBox(
        constraints: const BoxConstraints(maxWidth: 1040),
        child: ListView(
          padding: const EdgeInsets.all(24),
          children: [
            if (error != null) ErrorNotice(error!, retry: load),
            if (loading) const Center(child: CircularProgressIndicator()),
            if (!revoked) ...[
              if (head)
                Wrap(
                  spacing: 12,
                  runSpacing: 8,
                  children: [
                    FilledButton.icon(
                      onPressed: busy ? null : copyInvite,
                      icon: const Icon(Icons.link),
                      label: const Text('Invitation'),
                    ),
                    OutlinedButton(
                      onPressed: busy ? null : transfer,
                      child: const Text('Transfer Head Coach'),
                    ),
                    TextButton(
                      onPressed: busy
                          ? null
                          : () => showDialog<void>(
                              context: context,
                              builder: (_) => InputDialog(
                                title: 'Rename group',
                                label: 'Group name',
                                initial: group['group_name'] as String,
                                save: (name) async {
                                  await widget.api.request('PATCH', path, {
                                    'group_name': name,
                                  });
                                  await load();
                                },
                              ),
                            ),
                      child: const Text('Rename group'),
                    ),
                  ],
                ),
              if (head)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 16),
                  child: Text(
                    'You are the Head Coach. Transfer responsibility before leaving.',
                  ),
                ),
              if (!head)
                Align(
                  alignment: Alignment.centerLeft,
                  child: TextButton(
                    onPressed: busy ? null : leave,
                    child: const Text('Leave group'),
                  ),
                ),
              const SizedBox(height: 24),
              DefaultTabController(
                length: head ? 2 : 1,
                child: Column(
                  children: [
                    TabBar(
                      tabs: [
                        Tab(text: 'Members (${members.length})'),
                        if (head) Tab(text: 'Requests (${requests.length})'),
                      ],
                    ),
                    SizedBox(
                      height: 500,
                      child: TabBarView(
                        children: [
                          memberList(members, false),
                          if (head) memberList(requests, true),
                        ],
                      ),
                    ),
                  ],
                ),
              ),
            ],
          ],
        ),
      ),
    ),
  );
  Widget memberList(List<Json> items, bool pending) => items.isEmpty
      ? Center(
          child: Text(
            pending ? 'No pending requests.' : 'No members to display.',
          ),
        )
      : ListView.builder(
          itemCount: items.length,
          itemBuilder: (context, index) {
            final member = items[index];
            final isHead = group['head_coach_user_id'] == member['user_id'];
            final requested = DateTime.parse(member['requested_at'] as String)
                .toLocal()
                .toString();
            return Card(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      member['display_name'] as String,
                      style: Theme.of(context).textTheme.titleMedium,
                    ),
                    Text(
                      '${isHead ? 'Head Coach' : member['user_type']}${pending ? ' · Requested $requested' : ''}',
                    ),
                    if (head && !isHead)
                      Wrap(
                        spacing: 8,
                        children: pending
                            ? [
                                TextButton(
                                  onPressed: busy
                                      ? null
                                      : () => review(member, 'approve'),
                                  child: const Text('Approve'),
                                ),
                                TextButton(
                                  onPressed: busy
                                      ? null
                                      : () => review(member, 'reject'),
                                  child: const Text('Reject'),
                                ),
                              ]
                            : [
                                TextButton(
                                  onPressed: busy
                                      ? null
                                      : () => review(member, 'remove'),
                                  child: const Text('Remove'),
                                ),
                              ],
                      ),
                  ],
                ),
              ),
            );
          },
        );
}
