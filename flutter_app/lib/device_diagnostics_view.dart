import 'package:material_ui/material_ui.dart';

import 'device_setup_store.dart';
import 'setup_diagnostics.dart';

class DeviceDiagnosticsPanel extends StatelessWidget {
  const DeviceDiagnosticsPanel({super.key, required this.store});
  final DeviceSetupStore store;
  @override
  Widget build(BuildContext context) {
    final data = store.diagnostics;
    if (!store.connected && data.local.isEmpty && data.events.isEmpty) {
      return const SizedBox();
    }
    return Card(
      child: ExpansionTile(
        key: const PageStorageKey('device-diagnostics'),
        initiallyExpanded: data.local.isNotEmpty,
        title: const Text('Device diagnostics'),
        subtitle: Text(
          !store.connected
              ? 'Disconnected · last received information'
              : !store.authorized
              ? 'Authorize Bluetooth to read controller diagnostics'
              : !store.supportsDiagnostics
              ? 'Controller diagnostic history is unavailable in this version'
              : 'Local Bluetooth · no Pi Wi-Fi required',
        ),
        children: [
          if (store.supportsDiagnostics && store.authorized)
            Align(
              alignment: Alignment.centerRight,
              child: TextButton.icon(
                onPressed: store.busy || store.readingDiagnostics
                    ? null
                    : store.refreshDiagnostics,
                icon: const Icon(Icons.refresh),
                label: const Text('Refresh diagnostics'),
              ),
            ),
          if (data.error != null)
            const Padding(
              padding: EdgeInsets.all(12),
              child: Text(
                'Could not refresh diagnostics. Previous information may be stale.',
              ),
            ),
          if (store.connected &&
              store.authorized &&
              store.supportsDiagnostics) ...[
            const ListTile(title: Text('Current status')),
            if (data.health.isEmpty)
              ListTile(
                title: Text(
                  data.scope == null
                      ? 'Waiting for controller status.'
                      : 'No current controller issues reported.',
                ),
              ),
            for (final issue in data.health)
              ListTile(
                leading: Icon(
                  issue['level'] == 'ERROR'
                      ? Icons.error_outline
                      : Icons.info_outline,
                ),
                title: Text(diagnosticMessage(issue['code'] as String)),
                subtitle: Text(
                  '${issue['component']}${issue['count'] == null ? '' : ' · ${issue['count']} pending'}',
                ),
              ),
          ],
          if (data.truncated)
            const Padding(
              padding: EdgeInsets.all(12),
              child: Text('Older diagnostics are no longer available.'),
            ),
          if (data.local.isNotEmpty || data.events.isNotEmpty)
            SizedBox(
              height: 220,
              child: ListView(
                key: const PageStorageKey('device-diagnostic-history'),
                primary: false,
                children: [
                  for (final event in [
                    ...data.local.reversed,
                    ...data.events.reversed,
                  ])
                    ListTile(
                      leading: Icon(
                        event.level == 'INFO'
                            ? Icons.check_circle_outline
                            : Icons.warning_amber,
                      ),
                      title: Text(event.message),
                      subtitle: Text(
                        '${event.source} · ${event.component}${event.source == 'Pi via Bluetooth' ? ' · ${(data.nowMs - event.atMs) ~/ 1000}s ago' : ''}',
                      ),
                    ),
                ],
              ),
            ),
        ],
      ),
    );
  }
}
