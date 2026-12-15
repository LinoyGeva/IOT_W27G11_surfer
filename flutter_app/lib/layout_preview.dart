import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'layout_surface.dart';
import 'preferences.dart';

Widget layoutPlaceholder(
  BuildContext context,
  Json definition, {
  Json? logColumns,
}) {
  final type = definition['type'] as String,
      settings = definition['settings'] as Json;
  return Card(
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Text(
            settings['title'] as String,
            style: Theme.of(context).textTheme.titleLarge,
          ),
          const SizedBox(height: 12),
          if (type == 'map_placeholder')
            const SizedBox(
              height: 100,
              child: Center(child: Text('Map — future feature.')),
            )
          else if (type == 'log_table') ...[
            SingleChildScrollView(
              scrollDirection: Axis.horizontal,
              child: DataTable(
                columns: [
                  for (final column in settings['visible_columns'] as List)
                    DataColumn(
                      label: Text(
                        logColumns?[column] as String? ?? column as String,
                      ),
                    ),
                ],
                rows: const [],
              ),
            ),
            const Text('No logs loaded.'),
          ] else if (type == 'log_details')
            const Text('Select a log to view its details.')
          else
            const Padding(
              padding: EdgeInsets.symmetric(vertical: 20),
              child: Text('No historical data loaded.'),
            ),
        ],
      ),
    ),
  );
}

class LayoutPreviewPage extends StatefulWidget {
  const LayoutPreviewPage({
    super.key,
    required this.api,
    required this.preferences,
    required this.screenContext,
    this.editing = false,
  });
  final DashboardApi api;
  final PreferencesStore preferences;
  final String screenContext;
  final bool editing;
  @override
  State<LayoutPreviewPage> createState() => _LayoutPreviewPageState();
}

class _LayoutPreviewPageState extends State<LayoutPreviewPage> {
  final surface = GlobalKey<LayoutSurfaceState>();
  bool dirty = false, allowPop = false;
  Future<void> close() async {
    if (!await surface.currentState!.confirmLeave() || !mounted) return;
    setState(() => allowPop = true);
    await WidgetsBinding.instance.endOfFrame;
    if (mounted) Navigator.pop(context);
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: allowPop || !dirty,
    onPopInvokedWithResult: (didPop, result) {
      if (!didPop) unawaited(close());
    },
    child: Scaffold(
      appBar: AppBar(
        title: Text(
          widget.preferences.options['contexts']?[widget
                      .screenContext]?['label']
                  as String? ??
              'Layout · ${widget.screenContext.replaceAll('_', ' ')}',
        ),
        leading: IconButton(
          tooltip: 'Back',
          onPressed: close,
          icon: const Icon(Icons.arrow_back),
        ),
      ),
      body: SingleChildScrollView(
        padding: const EdgeInsets.all(20),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            const Text('Layout preview · no session or log data loaded.'),
            const SizedBox(height: 12),
            LayoutSurface(
              key: surface,
              api: widget.api,
              screenContext: widget.screenContext,
              preferences: widget.preferences,
              startEditing: widget.editing,
              render: (context, definition) => layoutPlaceholder(
                context,
                definition,
                logColumns: widget.preferences.options['log_columns'] as Json?,
              ),
              onDocument: (_) {
                final next = surface.currentState?.dirty ?? false;
                if (mounted && next != dirty) setState(() => dirty = next);
              },
            ),
          ],
        ),
      ),
    ),
  );
}
