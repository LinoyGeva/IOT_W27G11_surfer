import 'dart:async';

import 'package:flutter/services.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'groups.dart';
import 'preferences.dart';
import 'settings.dart';
import 'sessions.dart';

enum Destination {
  live,
  history,
  liveLogs,
  historicalLogs,
  groups,
  management,
  settings,
}

const titles = {
  Destination.live: 'Live',
  Destination.history: 'History',
  Destination.liveLogs: 'Live Logs',
  Destination.historicalLogs: 'Historical Logs',
  Destination.groups: 'Groups',
  Destination.management: 'Group Management',
  Destination.settings: 'Settings',
};

class CloseMenuIntent extends Intent {
  const CloseMenuIntent();
}

class DashboardShell extends StatefulWidget {
  const DashboardShell({
    super.key,
    required this.api,
    required this.me,
    required this.preferences,
    required this.refreshProfile,
    required this.profileSaved,
    required this.signOut,
  });
  final DashboardApi api;
  final Json me;
  final PreferencesStore preferences;
  final Future<void> Function() refreshProfile, signOut;
  final void Function(Json) profileSaved;
  @override
  State<DashboardShell> createState() => _DashboardShellState();
}

class _DashboardShellState extends State<DashboardShell> {
  final scaffold = GlobalKey<ScaffoldState>();
  final settingsKey = GlobalKey<SettingsPageState>();
  final trigger = FocusNode(debugLabel: 'Navigation menu');
  final drawerScope = FocusScopeNode(
    debugLabel: 'Navigation choices',
    traversalEdgeBehavior: TraversalEdgeBehavior.closedLoop,
  );
  Destination selected = Destination.groups;
  final visited = <Destination>{Destination.groups};
  bool canManage = false;
  String? historySession;
  StreamSubscription<void>? updates;
  String get role => widget.me['user']['user_type'] as String;
  List<Destination> get allowed => [
    if (role != 'surfer') Destination.live,
    Destination.history,
    if (role == 'admin') ...[Destination.liveLogs, Destination.historicalLogs],
    Destination.groups,
    if (role != 'surfer' && canManage) Destination.management,
    Destination.settings,
  ];
  @override
  void initState() {
    super.initState();
    final screen = Uri.base.queryParameters['screen'];
    if (screen == 'history') selected = Destination.history;
    if (screen == 'live' && role != 'surfer') selected = Destination.live;
    visited.add(selected);
    unawaited(loadMemberships());
    updates = widget.api.changes.listen(
      (_) => unawaited(loadMemberships()),
      onError: (_) {},
    );
  }

  Future<void> loadMemberships() async {
    try {
      final groups = await widget.api.list('/groups');
      if (!mounted) return;
      setState(() {
        canManage = groups.any(
          (entry) =>
              entry['membership']['membership_status'] == 'approved' &&
              entry['group']['head_coach_user_id'] ==
                  widget.me['user']['user_id'],
        );
        if (selected == Destination.management && !canManage) {
          selected = Destination.groups;
        }
      });
    } catch (_) {
      if (mounted) setState(() => canManage = false);
    }
  }

  Future<void> navigate(Destination? destination) async {
    scaffold.currentState?.closeDrawer();
    if (destination != null && !allowed.contains(destination)) return;
    if (selected == Destination.settings &&
        destination != selected &&
        !await settingsKey.currentState!.confirmLeave()) {
      return;
    }
    if (!mounted) return;
    if (destination == null) {
      await widget.signOut();
    } else {
      setState(() {
        selected = destination;
        visited.add(destination);
      });
    }
  }

  @override
  void dispose() {
    unawaited(updates?.cancel());
    trigger.dispose();
    drawerScope.dispose();
    super.dispose();
  }

  @override
  Widget build(BuildContext context) => Shortcuts(
    shortcuts: {
      const SingleActivator(LogicalKeyboardKey.escape): const CloseMenuIntent(),
    },
    child: Actions(
      actions: {
        CloseMenuIntent: CallbackAction<CloseMenuIntent>(
          onInvoke: (_) {
            if (scaffold.currentState?.isDrawerOpen == true) {
              scaffold.currentState!.closeDrawer();
            }
            return null;
          },
        ),
      },
      child: Scaffold(
        key: scaffold,
        appBar: AppBar(
          title: Text('AeroVision · ${titles[selected]}'),
          leading: IconButton(
            focusNode: trigger,
            tooltip: 'Open navigation',
            icon: const Icon(Icons.menu),
            onPressed: () {
              if (scaffold.currentState!.isDrawerOpen) {
                scaffold.currentState!.closeDrawer();
              } else {
                scaffold.currentState!.openDrawer();
              }
            },
          ),
        ),
        onDrawerChanged: (open) {
          if (!open) {
            WidgetsBinding.instance.addPostFrameCallback((_) {
              if (mounted) trigger.requestFocus();
            });
          }
        },
        drawer: Drawer(
          child: FocusScope(
            node: drawerScope,
            child: SafeArea(
              child: ListView(
                children: [
                  ListTile(
                    leading: IconButton(
                      tooltip: 'Toggle navigation',
                      icon: const Icon(Icons.menu),
                      onPressed: () => scaffold.currentState!.closeDrawer(),
                    ),
                    title: const Text('AeroVision'),
                    trailing: IconButton(
                      autofocus: true,
                      tooltip: 'Close navigation',
                      icon: const Icon(Icons.close),
                      onPressed: () => scaffold.currentState!.closeDrawer(),
                    ),
                  ),
                  for (final destination in allowed)
                    ListTile(
                      title: Text(titles[destination]!),
                      selected: selected == destination,
                      onTap: () => navigate(destination),
                    ),
                  const Divider(),
                  ListTile(
                    title: const Text('Sign out'),
                    leading: const Icon(Icons.logout),
                    onTap: () => navigate(null),
                  ),
                ],
              ),
            ),
          ),
        ),
        body: IndexedStack(
          index: Destination.values.indexOf(selected),
          children: [
            for (final destination in Destination.values) page(destination),
          ],
        ),
      ),
    ),
  );
  Widget page(Destination destination) {
    if ((destination == Destination.live ||
            destination == Destination.history) &&
        visited.contains(destination) &&
        allowed.contains(destination)) {
      final mode = destination == Destination.live ? 'live' : 'history';
      return SessionsPage(
        key: ValueKey(destination),
        api: widget.api,
        role: role,
        mode: mode,
        preferences: widget.preferences,
        active: selected == destination,
        openHistory: (id) => setState(() {
          historySession = id;
          selected = Destination.history;
          visited.add(Destination.history);
        }),
        initialSession:
            destination == Destination.history && historySession != null
            ? historySession
            : Uri.base.queryParameters['screen'] == mode
            ? Uri.base.queryParameters['session']
            : null,
      );
    }
    if (destination == Destination.settings) {
      return SettingsPage(
        key: settingsKey,
        store: widget.preferences,
        me: widget.me,
        profileSaved: widget.profileSaved,
      );
    }
    if (destination == Destination.groups ||
        destination == Destination.management) {
      return GroupsPage(
        key: ValueKey(destination),
        api: widget.api,
        me: widget.me,
        refreshProfile: widget.refreshProfile,
        signOut: widget.signOut,
        embedded: true,
        managementOnly: destination == Destination.management,
      );
    }
    return Center(
      child: Padding(
        padding: const EdgeInsets.all(24),
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              destination == Destination.liveLogs ||
                      destination == Destination.historicalLogs
                  ? Icons.receipt_long_outlined
                  : Icons.sailing_outlined,
              size: 48,
            ),
            const SizedBox(height: 16),
            Text(
              titles[destination]!,
              style: Theme.of(context).textTheme.headlineMedium,
            ),
            const SizedBox(height: 12),
            Text(
              destination == Destination.history
                  ? 'Session browsing is not available yet.'
                  : destination == Destination.live
                  ? 'Live telemetry viewing is not available yet.'
                  : 'Log viewing is not available yet.',
            ),
          ],
        ),
      ),
    );
  }
}
