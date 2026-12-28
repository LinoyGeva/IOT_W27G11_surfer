import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'fullscreen.dart';
import 'layout_surface.dart';
import 'live_store.dart';
import 'preferences.dart';
import 'session_browser.dart';
import 'session_recording_status.dart';
import 'telemetry_widgets.dart';
import 'telemetry_status.dart';

class LiveView extends StatefulWidget {
  const LiveView({
    super.key,
    required this.api,
    required this.ids,
    required this.preferences,
    required this.changeSelection,
    required this.openHistory,
    this.active = true,
    this.selectionChanged,
  });
  final DashboardApi api;
  final List<String> ids;
  final PreferencesStore preferences;
  final VoidCallback changeSelection;
  final ValueChanged<String> openHistory;
  final ValueChanged<List<String>>? selectionChanged;
  final bool active;
  @override
  State<LiveView> createState() => _LiveViewState();
}

class _LiveViewState extends State<LiveView> {
  late final store = LiveStore(widget.api, widget.ids)..chartRequests = [];
  final surface = GlobalKey<LayoutSurfaceState>();
  late String focus = widget.ids.first;
  bool split = false;
  Json? layout;
  late List<String> reportedIds = [...widget.ids];
  static const palette = [
    Color(0xFF147AAB),
    Color(0xFFD66A13),
    Color(0xFF238A58),
    Color(0xFF925DCE),
  ];
  late final colors = {
    for (var i = 0; i < widget.ids.length; i++)
      widget.ids[i]: palette[i % palette.length],
  };
  Json get definitions => widget.preferences.options['metrics'] as Json;
  String get timezone => widget.preferences.saved['timezone'] as String;
  List<Json> get items => (store.display?['items'] as List? ?? [])
      .cast<Json>()
      .where((item) => item['latest'] != null)
      .toList();
  String id(Json item) => item['metadata']['session']['session_id'] as String;
  String name(Json item) => item['metadata']['owner']['display_name'] as String;
  @override
  void initState() {
    super.initState();
    store.addListener(syncSelection);
    if (widget.active) store.start();
  }

  void syncSelection() {
    if (reportedIds.length == store.ids.length &&
        reportedIds.every(store.ids.contains)) {
      return;
    }
    reportedIds = [...store.ids];
    widget.selectionChanged?.call(reportedIds);
    updateCharts();
  }

  @override
  void didUpdateWidget(covariant LiveView old) {
    super.didUpdateWidget(old);
    if (old.active != widget.active) {
      if (widget.active) {
        store.start();
        unawaited(surface.currentState?.load());
      } else {
        store.stop();
      }
    }
  }

  @override
  void dispose() {
    store.removeListener(syncSelection);
    store.dispose();
    super.dispose();
  }

  List<String> sourceIds(String source) {
    if (source == 'selection') return [...store.ids];
    if (source == 'focus') return store.ids.contains(focus) ? [focus] : [];
    final slot = int.parse(source.substring(5)) - 1;
    return slot < widget.ids.length && store.ids.contains(widget.ids[slot])
        ? [widget.ids[slot]]
        : [];
  }

  List<Json> bound(String source) {
    final ids = sourceIds(source);
    return items.where((item) => ids.contains(id(item))).toList();
  }

  void updateCharts() {
    if (layout == null) return;
    unawaited(
      store.setCharts([
        for (final definition in (layout!['widgets'] as List).cast<Json>())
          if (definition['type'] == 'time_chart')
            {
              'metric': definition['settings']['metric'],
              'minutes': definition['settings']['window_minutes'],
              'ids': sourceIds(definition['settings']['source'] as String),
            },
      ]),
    );
  }

  Future<void> changeSelection() async {
    if (await surface.currentState!.confirmLeave()) widget.changeSelection();
  }

  Future<void> fullscreen() async {
    try {
      await toggleFullscreen();
    } catch (_) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(
          const SnackBar(
            content: Text('Full screen is unavailable in this browser.'),
          ),
        );
      }
    }
  }

  Widget render(BuildContext context, Json definition) {
    if (store.display == null && definition['type'] != 'map_placeholder') {
      return const Card(
        child: Padding(
          padding: EdgeInsets.all(16),
          child: Text('Waiting for telemetry…'),
        ),
      );
    }
    return TelemetryWidgets(
      context: context,
      preferences: widget.preferences,
      snapshot: store.display ?? {},
      cursor: store.cursor,
      charts: store.displayCharts,
      chartErrors: store.chartErrors,
      colors: colors,
      bound: bound,
      chartKey: LiveStore.chartKey,
      retry: () => store.refresh(force: true),
      loading: store.loading,
      frozen: store.frozen,
      split: split,
    ).render(context, definition);
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: store,
    builder: (_, _) => ListView(
      padding: const EdgeInsets.all(20),
      children: [
        Wrap(
          spacing: 12,
          runSpacing: 8,
          crossAxisAlignment: WrapCrossAlignment.center,
          children: [
            Text(
              'Live telemetry',
              style: Theme.of(context).textTheme.headlineMedium,
            ),
            OutlinedButton.icon(
              onPressed: changeSelection,
              icon: const Icon(Icons.arrow_back),
              label: const Text('Change selection'),
            ),
            OutlinedButton.icon(
              onPressed: fullscreen,
              icon: const Icon(Icons.fullscreen),
              label: const Text('Full screen'),
            ),
            FilledButton.icon(
              onPressed: store.display == null || store.loading
                  ? null
                  : store.frozen
                  ? () => store.resume()
                  : store.freeze,
              icon: Icon(store.frozen ? Icons.play_arrow : Icons.pause),
              label: Text(store.frozen ? 'Back to live' : 'Freeze view'),
            ),
            if (MediaQuery.sizeOf(context).width >= 768 &&
                items.length > 1) ...[
              ChoiceChip(
                label: const Text('Compare'),
                selected: !split,
                onSelected: (_) => setState(() => split = false),
              ),
              ChoiceChip(
                label: const Text('Split'),
                selected: split,
                onSelected: (_) => setState(() => split = true),
              ),
            ],
          ],
        ),
        const SizedBox(height: 12),
        TelemetryStatus(
          transport: store.transport,
          busy: store.loading && store.display == null,
          notice: store.notice,
          error: store.error,
          retry: () => store.refresh(force: true),
        ),
        if (store.ids.isEmpty)
          const Text(
            'No accessible sessions remain. Change selection to continue.',
          ),
        if (store.display != null)
          Text(
            '${store.frozen ? 'Frozen at' : 'Last synchronized'}: ${formatTime(store.display!['as_of'] as String, timezone)}',
          ),
        // Keep controller status current even when the user freezes chart values.
        for (final item
            in (store.snapshot?['items'] as List? ?? []).cast<Json>())
          if (item['latest'] != null)
            SessionRecordingStatus(
              session: item['metadata']['session'] as Json,
              name: name(item),
              timezone: timezone,
            ),
        for (final item in items)
          if (sessionTimeNotice(item['metadata']['session'] as Json) != null)
            Text(
              '${name(item)} · ${sessionTimeNotice(item['metadata']['session'] as Json)}',
            ),
        if (items.length > 1)
          Wrap(
            spacing: 8,
            runSpacing: 4,
            children: [
              for (final item in items)
                ChoiceChip(
                  label: Text('Focus ${name(item)}'),
                  selected: focus == id(item),
                  onSelected: (_) {
                    setState(() => focus = id(item));
                    updateCharts();
                  },
                ),
            ],
          ),
        for (final item
            in (store.snapshot?['items'] as List? ?? []).cast<Json>())
          if (item['latest'] == null)
            Card(
              child: Padding(
                padding: const EdgeInsets.all(16),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text('${name(item)} · session ended'),
                    const Text('Open the recorded session in History.'),
                    OutlinedButton(
                      onPressed: () async {
                        if (await surface.currentState!.confirmLeave()) {
                          widget.openHistory(id(item));
                        }
                      },
                      child: const Text('Open history'),
                    ),
                  ],
                ),
              ),
            ),
        const SizedBox(height: 12),
        LayoutSurface(
          key: surface,
          api: widget.api,
          screenContext: widget.ids.length == 1
              ? 'telemetry_live_single'
              : 'telemetry_live_multi',
          preferences: widget.preferences,
          render: render,
          onDocument: (document) {
            layout = document;
            updateCharts();
          },
        ),
      ],
    ),
  );
}
