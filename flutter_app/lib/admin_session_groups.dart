import 'package:material_ui/material_ui.dart';

import 'api.dart';

/// Multiple memberships can expose the same session in several branches;
/// selection and authorization remain keyed by the original session UUID.
class AdminSessionGroups extends StatelessWidget {
  const AdminSessionGroups({
    super.key,
    required this.groups,
    required this.surfers,
    required this.sessions,
    required this.sessionCard,
    this.groupId,
    this.surferId,
  });
  final List<Json> groups, surfers, sessions;
  final Widget Function(Json) sessionCard;
  final String? groupId, surferId;

  @override
  Widget build(BuildContext context) {
    final ordered =
        groups
            .where((g) => groupId == null || g['group_id'] == groupId)
            .toList()
          ..sort((a, b) {
            final name = (a['group_name'] as String).toLowerCase().compareTo(
              (b['group_name'] as String).toLowerCase(),
            );
            return name != 0
                ? name
                : (a['group_id'] as String).compareTo(b['group_id'] as String);
          });
    final people =
        surfers
            .where((s) => surferId == null || s['user']['user_id'] == surferId)
            .toList()
          ..sort((a, b) {
            final name = (a['user']['display_name'] as String)
                .toLowerCase()
                .compareTo((b['user']['display_name'] as String).toLowerCase());
            return name != 0
                ? name
                : (a['user']['user_id'] as String).compareTo(
                    b['user']['user_id'] as String,
                  );
          });
    List<Json> members(String? id) => people.where((person) {
      final memberships = (person['matching_groups'] as List? ?? const []);
      return id == null
          ? memberships.isEmpty
          : memberships.any((g) => g['group_id'] == id);
    }).toList();
    Widget branch(String id, String name, List<Json> entries) => Card(
      child: ExpansionTile(
        key: PageStorageKey('admin-session-group-$id'),
        initiallyExpanded: groupId != null || ordered.length <= 1,
        leading: const Icon(Icons.group),
        title: Text(name),
        subtitle: Text('${entries.length} surfers'),
        children: [
          for (final person in entries)
            ExpansionTile(
              key: PageStorageKey(
                'admin-session-surfer-$id-${person['user']['user_id']}',
              ),
              initiallyExpanded: surferId != null || entries.length == 1,
              title: Text(person['user']['display_name'] as String),
              children: [
                if (!sessions.any(
                  (view) =>
                      view['owner']['user_id'] == person['user']['user_id'],
                ))
                  const Padding(
                    padding: EdgeInsets.all(16),
                    child: Text('No matching sessions in this page.'),
                  ),
                for (final view in sessions.where(
                  (view) =>
                      view['owner']['user_id'] == person['user']['user_id'],
                ))
                  sessionCard(view),
              ],
            ),
        ],
      ),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        for (final group in ordered)
          if (members(group['group_id'] as String).isNotEmpty)
            branch(
              group['group_id'] as String,
              group['group_name'] as String,
              members(group['group_id'] as String),
            ),
        if (groupId == null && members(null).isNotEmpty)
          branch('ungrouped', 'Ungrouped', members(null)),
      ],
    );
  }
}
