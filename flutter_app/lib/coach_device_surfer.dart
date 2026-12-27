import 'package:material_ui/material_ui.dart';

import 'api.dart';

/// Reuses the backend's authorized surfer list; assignment rechecks memberships.
class CoachDeviceSurfer extends StatefulWidget {
  const CoachDeviceSurfer({
    super.key,
    required this.api,
    this.allSurfers = false,
    required this.enabled,
    required this.selected,
    required this.onSelected,
  });
  final DashboardApi api;
  final bool allSurfers;
  final bool enabled;
  final String? selected;
  final void Function(Json) onSelected;
  @override
  State<CoachDeviceSurfer> createState() => _CoachDeviceSurferState();
}

class _CoachDeviceSurferState extends State<CoachDeviceSurfer> {
  List<Json> surfers = [];
  bool loading = true;
  String? error;
  @override
  void initState() {
    super.initState();
    load();
  }

  Future<void> load() async {
    setState(() {
      loading = true;
      error = null;
    });
    try {
      final rows = await widget.api.list(
        widget.allSurfers
            ? '/controller/surfers'
            : '/surfers?mode=live&scope=authorized',
      );
      if (mounted) setState(() => surfers = rows);
    } catch (_) {
      if (mounted) {
        setState(() => error = 'Unable to load surfers. Retry when online.');
      }
    } finally {
      if (mounted) setState(() => loading = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final groups = <String, Json>{};
    for (final surfer in surfers) {
      for (final group in (surfer['matching_groups'] as List).cast<Json>()) {
        groups[group['group_id'] as String] = group;
      }
    }
    final ordered = groups.values.toList()
      ..sort(
        (a, b) =>
            (a['group_name'] as String).compareTo(b['group_name'] as String),
      );
    return Card(
      child: Padding(
        padding: const EdgeInsets.all(16),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.stretch,
          children: [
            Row(
              children: [
                Expanded(
                  child: Text(
                    'Record for a surfer',
                    style: Theme.of(context).textTheme.titleMedium,
                  ),
                ),
                IconButton(
                  tooltip: 'Refresh surfers',
                  onPressed: widget.enabled && !loading ? load : null,
                  icon: const Icon(Icons.refresh),
                ),
              ],
            ),
            Text(
              widget.allSurfers
                  ? 'Choose any surfer. Sessions on this Pi will belong to that surfer.'
                  : 'Choose a surfer from your groups. Sessions on this Pi will belong to that surfer.',
            ),
            if (loading) const LinearProgressIndicator(),
            if (error != null) Text(error!),
            if (!loading && error == null && surfers.isEmpty)
              const Text('No surfers are available.'),
            if (widget.allSurfers)
              for (final entry in surfers) surferTile(entry),
            if (!widget.allSurfers)
              for (final group in ordered)
                ExpansionTile(
                  key: ValueKey(group['group_id']),
                  initiallyExpanded: ordered.length == 1,
                  title: Text(group['group_name'] as String),
                  children: [
                    for (final entry in surfers.where(
                      (s) => (s['matching_groups'] as List).any(
                        (g) => g['group_id'] == group['group_id'],
                      ),
                    ))
                      surferTile(entry),
                  ],
                ),
          ],
        ),
      ),
    );
  }

  Widget surferTile(Json entry) => ListTile(
    leading: Icon(
      widget.selected == entry['user']['user_id']
          ? Icons.radio_button_checked
          : Icons.radio_button_unchecked,
    ),
    title: Text(entry['user']['display_name'] as String),
    selected: widget.selected == entry['user']['user_id'],
    enabled: widget.enabled,
    onTap: () => widget.onSelected(entry['user'] as Json),
  );
}
