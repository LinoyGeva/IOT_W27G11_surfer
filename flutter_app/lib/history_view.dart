import 'dart:async';

import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'format_time.dart';
import 'fullscreen.dart';
import 'history_store.dart';
import 'layout_surface.dart';
import 'playback_time.dart';
import 'preferences.dart';
import 'session_browser.dart';
import 'telemetry_widgets.dart';
import 'telemetry_chart.dart';
import 'telemetry_values.dart';
import 'telemetry_status.dart';

class HistoryView extends StatefulWidget {
  const HistoryView({
    super.key,
    required this.api,
    required this.ids,
    required this.preferences,
    required this.changeSelection,
    this.selectionChanged,
    this.initialCursor,
    this.active = true,
  });
  final DashboardApi api;
  final List<String> ids;
  final PreferencesStore preferences;
  final ValueChanged<DateTime?> changeSelection;
  final ValueChanged<List<String>>? selectionChanged;
  final DateTime? initialCursor;
  final bool active;
  @override
  State<HistoryView> createState() => _HistoryViewState();
}

class _HistoryViewState extends State<HistoryView> {
  late final store = HistoryStore(
    widget.api,
    widget.ids,
    initialCursor: widget.initialCursor,
  );
  final surface = GlobalKey<LayoutSurfaceState>();
  Json? layout;
  bool split = false, returning = false, graphs = true;
  DateTime? dragging;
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
  String get timezone => widget.preferences.saved['timezone'] as String;
  List<Json> get items =>
      (store.snapshot?['items'] as List? ?? []).cast<Json>();
  String id(Json item) => item['metadata']['session']['session_id'] as String;
  String name(Json item) => item['metadata']['owner']['display_name'] as String;
  @override
  void initState() {
    super.initState();
    store.addListener(sync);
    if (widget.active) store.startWatching();
  }

  void sync() {
    if (reportedIds.length != store.ids.length ||
        !reportedIds.every(store.ids.contains)) {
      reportedIds = [...store.ids];
      widget.selectionChanged?.call(reportedIds);
      updateCharts();
      if (store.ids.isEmpty && !returning) {
        returning = true;
        WidgetsBinding.instance.addPostFrameCallback((_) async {
          if (mounted) await changeSelection();
        });
      }
    }
  }

  @override
  void didUpdateWidget(covariant HistoryView old) {
    super.didUpdateWidget(old);
    if (old.active != widget.active) {
      if (widget.active) {
        store.startWatching();
        unawaited(surface.currentState?.load());
      } else {
        store.stop();
      }
    }
  }

  @override
  void dispose() {
    store.removeListener(sync);
    store.dispose();
    super.dispose();
  }

  List<String> sourceIds(String source) {
    if (source == 'selection') return [...store.ids];
    if (source == 'focus') {
      return store.ids.contains(store.focus) ? [store.focus!] : [];
    }
    final slot = int.parse(source.substring(5)) - 1;
    return slot < widget.ids.length && store.ids.contains(widget.ids[slot])
        ? [widget.ids[slot]]
        : [];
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
    if (await surface.currentState!.confirmLeave()) {
      store.pause();
      widget.changeSelection(store.cursor);
    }
  }

  Future<void> fullScreen() async {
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

  Future<void> timeDialog({bool segment = false}) async {
    store.pause();
    if (store.start == null || store.end == null) return;
    final result = await showDialog<(DateTime, DateTime?)>(
      context: context,
      builder: (_) => PlaybackTimeDialog(
        timezone: timezone,
        from: segment ? store.commonStart! : store.start!,
        to: segment ? store.commonEnd! : store.end!,
        segment: segment,
      ),
    );
    if (!mounted || result == null) return;
    if (segment) {
      store.setSegment(result.$1, result.$2!);
    } else {
      await store.seek(result.$1);
    }
  }

  Widget render(BuildContext context, Json definition) {
    if (store.snapshot == null && definition['type'] != 'map_placeholder') {
      return Card(
        child: Padding(
          padding: const EdgeInsets.all(16),
          child: Text(
            store.loading
                ? 'Positioning recorded values…'
                : 'Recorded values unavailable.',
          ),
        ),
      );
    }
    return TelemetryWidgets(
      context: context,
      preferences: widget.preferences,
      snapshot: store.snapshot ?? {},
      cursor: store.cursor ?? DateTime.now().toUtc(),
      charts: store.charts,
      chartErrors: store.chartErrors,
      colors: colors,
      bound: (source) =>
          items.where((item) => sourceIds(source).contains(id(item))).toList(),
      chartKey: HistoryStore.chartKey,
      retry: store.refresh,
      loading: store.loading,
      history: true,
      split: split,
    ).render(context, definition);
  }

  @override
  Widget build(BuildContext context) => ListenableBuilder(
    listenable: store,
    builder: (_, _) {
      final ready =
          store.snapshot != null &&
          store.cursor != null &&
          store.start != null &&
          store.end != null;
      return ListView(
        padding: const EdgeInsets.all(20),
        children: [
          Wrap(
            spacing: 12,
            runSpacing: 8,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              Text(
                'Historical playback',
                style: Theme.of(context).textTheme.headlineMedium,
              ),
              OutlinedButton.icon(
                onPressed: changeSelection,
                icon: const Icon(Icons.arrow_back),
                label: const Text('Change selection'),
              ),
              OutlinedButton.icon(
                onPressed: fullScreen,
                icon: const Icon(Icons.fullscreen),
                label: const Text('Full screen'),
              ),
              OutlinedButton.icon(
                onPressed: store.loading
                    ? null
                    : () => store.refresh(force: true),
                icon: const Icon(Icons.refresh),
                label: const Text('Refresh records'),
              ),
            ],
          ),
          const SizedBox(height: 12),
          const Text(
            'Recorded data · one shared playback cursor. Gaps remain missing; buffered uploads are refreshed automatically.',
          ),
          TelemetryStatus(
            transport: store.transport,
            busy: store.loading && store.snapshot == null,
            error: store.error,
            notice: store.notice,
            retry: () => store.refresh(force: true),
          ),
          if (store.commonStart != null)
            Text(
              'Common range: ${formatTime(store.commonStart!.toIso8601String(), timezone)} – ${formatTime(store.commonEnd!.toIso8601String(), timezone)}',
            ),
          for (final item in items)
            if (sessionTimeNotice(item['metadata']['session'] as Json) != null)
              Text(
                '${name(item)} · ${sessionTimeNotice(item['metadata']['session'] as Json)}',
              ),
          if (store.cursor != null)
            SelectableText(
              'Playback time: ${formatTime(store.cursor!.toIso8601String(), timezone)}',
            ),
          if (ready) ...[
            Slider(
              key: const Key('playback-timeline'),
              min: 0,
              max: store.end!
                  .difference(store.start!)
                  .inMilliseconds
                  .toDouble(),
              value: (dragging ?? store.cursor!)
                  .difference(store.start!)
                  .inMilliseconds
                  .toDouble()
                  .clamp(
                    0,
                    store.end!
                        .difference(store.start!)
                        .inMilliseconds
                        .toDouble(),
                  ),
              onChangeStart: (_) {
                store.pause();
              },
              onChanged: (value) {
                unawaited(
                  store.seek(
                    store.start!.add(Duration(milliseconds: value.round())),
                  ),
                );
                setState(
                  () => dragging = store.start!.add(
                    Duration(milliseconds: value.round()),
                  ),
                );
              },
              onChangeEnd: (value) {
                final target = store.start!.add(
                  Duration(milliseconds: value.round()),
                );
                setState(() => dragging = null);
                unawaited(store.seek(target));
              },
            ),
          ],
          Wrap(
            spacing: 8,
            runSpacing: 8,
            crossAxisAlignment: WrapCrossAlignment.center,
            children: [
              FilledButton.icon(
                onPressed: !ready
                    ? null
                    : store.playing
                    ? store.pause
                    : store.play,
                icon: Icon(store.playing ? Icons.pause : Icons.play_arrow),
                label: Text(store.playing ? 'Pause' : 'Play'),
              ),
              OutlinedButton(
                onPressed: !ready ? null : () => store.jump(-10),
                child: const Text('Back 10 s'),
              ),
              OutlinedButton(
                onPressed: !ready ? null : () => store.jump(10),
                child: const Text('Forward 10 s'),
              ),
              OutlinedButton(
                onPressed: !ready ? null : () => store.step('previous'),
                child: const Text('Previous sample'),
              ),
              OutlinedButton(
                onPressed: !ready ? null : () => store.step('next'),
                child: const Text('Next sample'),
              ),
              SizedBox(
                width: 125,
                child: DropdownButtonFormField<double>(
                  key: ValueKey(store.rate),
                  initialValue: store.rate,
                  decoration: const InputDecoration(labelText: 'Speed'),
                  items: [
                    for (final rate in [0.25, 0.5, 1.0, 2.0, 4.0])
                      DropdownMenuItem(value: rate, child: Text('${rate}x')),
                  ],
                  onChanged: (value) {
                    if (value != null) store.setRate(value);
                  },
                ),
              ),
              OutlinedButton(
                onPressed: !ready ? null : timeDialog,
                child: const Text('Go to time'),
              ),
              OutlinedButton(
                onPressed: !ready ? null : () => timeDialog(segment: true),
                child: const Text('Select segment'),
              ),
              FilterChip(
                label: const Text('Loop segment'),
                selected: store.loop,
                onSelected: store.segmentStart == null
                    ? null
                    : (value) => setState(() => store.loop = value),
              ),
              TextButton(
                onPressed: store.segmentStart == null ? null : store.resetRange,
                child: const Text('Reset range'),
              ),
              if (items.length > 1 &&
                  MediaQuery.sizeOf(context).width >= 768) ...[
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
          if (store.segmentStart != null)
            Text(
              'Active segment: ${formatTime(store.start!.toIso8601String(), timezone)} – ${formatTime(store.end!.toIso8601String(), timezone)}',
            ),
          Wrap(
            spacing: 8,
            children: [
              for (final item in items)
                InputChip(
                  label: Text('Focus ${name(item)}'),
                  selected: store.focus == id(item),
                  onPressed: () {
                    setState(() => store.focus = id(item));
                    updateCharts();
                  },
                  onDeleted: () async {
                    if (await surface.currentState!.confirmLeave()) {
                      await store.remove(id(item));
                    }
                  },
                ),
            ],
          ),
          const SizedBox(height: 12),
          Wrap(
            spacing: 8,
            children: [
              ChoiceChip(
                label: const Text('Variable graphs'),
                selected: graphs,
                onSelected: (_) => setState(() => graphs = true),
              ),
              ChoiceChip(
                label: const Text('Dashboard'),
                selected: !graphs,
                onSelected: (_) => setState(() => graphs = false),
              ),
            ],
          ),
          const SizedBox(height: 12),
          if (graphs && store.snapshot != null)
            for (final metric in store.metrics.keys)
              Card(
                key: ValueKey('history-graph-$metric'),
                child: Padding(
                  padding: const EdgeInsets.all(16),
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text(
                        store.metrics[metric]['label'] as String,
                        style: Theme.of(context).textTheme.titleLarge,
                      ),
                      TelemetryChart(
                        series: {
                          for (final item in items)
                            if (store.seriesFor(id(item), metric) != null)
                              id(item): store.seriesFor(id(item), metric)!,
                        },
                        colors: colors,
                        metric: metric,
                        speedUnit: widget.preferences.speedUnit,
                        unit: displayUnit(
                          metric,
                          store.metrics[metric] as Json,
                          widget.preferences,
                        ),
                        cursor: store.cursor,
                        names: {for (final item in items) id(item): name(item)},
                        onSeek: (time) => unawaited(store.seek(time)),
                      ),
                    ],
                  ),
                ),
              ),
          Offstage(
            offstage: graphs,
            child: LayoutSurface(
              key: surface,
              api: widget.api,
              screenContext: widget.ids.length == 1
                  ? 'telemetry_history_single'
                  : 'telemetry_history_multi',
              preferences: widget.preferences,
              render: render,
              onDocument: (document) {
                layout = document;
                updateCharts();
              },
            ),
          ),
        ],
      );
    },
  );
}

/// Owns form controllers until the dialog route has fully closed.
class PlaybackTimeDialog extends StatefulWidget {
  const PlaybackTimeDialog({
    super.key,
    required this.timezone,
    required this.from,
    required this.to,
    this.segment = false,
  });
  final String timezone;
  final DateTime from, to;
  final bool segment;
  @override
  State<PlaybackTimeDialog> createState() => _PlaybackTimeDialogState();
}

class _PlaybackTimeDialogState extends State<PlaybackTimeDialog> {
  final first = TextEditingController(), last = TextEditingController();
  String? error;
  @override
  void dispose() {
    first.dispose();
    last.dispose();
    super.dispose();
  }

  void submit() {
    try {
      final from = parsePlaybackTime(first.text, widget.timezone);
      final to = widget.segment
          ? parsePlaybackTime(last.text, widget.timezone)
          : null;
      if (from.isBefore(widget.from) ||
          from.isAfter(widget.to) ||
          to != null && (to.isAfter(widget.to) || !from.isBefore(to))) {
        throw FormatException(
          widget.segment
              ? 'Choose a positive segment within the common range.'
              : 'Choose a time within the active range.',
        );
      }
      Navigator.pop(context, (from, to));
    } on FormatException catch (failure) {
      setState(() => error = failure.message);
    }
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: Text(widget.segment ? 'Select segment' : 'Go to time'),
    content: SizedBox(
      width: 440,
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(
              'Timezone: ${widget.timezone}. Use YYYY-MM-DD HH:mm:ss. An explicit Z or UTC offset is also accepted.',
            ),
            const SizedBox(height: 8),
            Text(
              'Allowed range: ${formatTime(widget.from.toIso8601String(), widget.timezone)} – ${formatTime(widget.to.toIso8601String(), widget.timezone)}',
            ),
            TextField(
              controller: first,
              decoration: InputDecoration(
                labelText: widget.segment ? 'Segment start' : 'Date and time',
              ),
            ),
            if (widget.segment)
              TextField(
                controller: last,
                decoration: const InputDecoration(labelText: 'Segment end'),
              ),
            if (error != null)
              Text(
                error!,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
          ],
        ),
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('Cancel'),
      ),
      FilledButton(
        onPressed: submit,
        child: Text(widget.segment ? 'Set segment' : 'Go'),
      ),
    ],
  );
}
