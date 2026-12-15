import 'dart:async';
import 'dart:math' as math;

import 'package:flutter/services.dart';
import 'package:flutter/gestures.dart';
import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'layout_guard.dart';
import 'layout_model.dart';
import 'layout_store.dart';
import 'preferences.dart';
import 'ui.dart';
import 'unsaved_changes.dart'
    if (dart.library.js_interop) 'unsaved_changes_web.dart';
import 'widget_configuration.dart';

typedef LayoutWidgetBuilder = Widget Function(
  BuildContext context,
  Json widget,
);

class CancelLayoutDrag extends Intent {
  const CancelLayoutDrag();
}

class LayoutSurface extends StatefulWidget {
  const LayoutSurface({
    super.key,
    required this.api,
    required this.screenContext,
    required this.preferences,
    required this.render,
    this.onDocument,
    this.startEditing = false,
  });
  final DashboardApi api;
  final String screenContext;
  final PreferencesStore preferences;
  final LayoutWidgetBuilder render;
  final ValueChanged<Json>? onDocument;
  final bool startEditing;
  @override
  State<LayoutSurface> createState() => LayoutSurfaceState();
}

class LayoutSurfaceState extends State<LayoutSurface> {
  late final store = LayoutStore(
    widget.api,
    widget.screenContext,
    widget.preferences,
  );
  LayoutGuard? guard;
  String? drag, cancelledDrag;
  int? dragPointer;
  final grid = GlobalKey();
  final editorFocus = FocusNode(debugLabel: 'Layout editor');
  String get size => breakpoint(MediaQuery.sizeOf(context).width);
  bool get dirty => store.dirty;
  Widget renderWidget(BuildContext context, Json definition) {
    try {
      return widget.render(context, definition);
    } catch (_) {
      return const ErrorNotice(
        'Unable to display this widget. Reload the page or remove it in Edit screen.',
      );
    }
  }

  @override
  void initState() {
    super.initState();
    store.addListener(changed);
    unawaited(load());
  }

  Future<void> load() async {
    await store.load();
    if (!mounted) return;
    if (widget.startEditing && store.saved != null) store.begin();
  }

  void changed() {
    setUnsavedChanges(store.dirty, owner: this);
    if (store.saved != null) widget.onDocument?.call(copyJson(store.document));
    if (mounted) setState(() {});
  }

  @override
  void didChangeDependencies() {
    super.didChangeDependencies();
    guard?.remove(this);
    guard = LayoutGuardScope.of(context);
    guard?.register(this, confirmLeave);
  }

  Future<bool> confirmLeave() async {
    if (store.saving) return false;
    if (store.dirty &&
        !await confirm(
          context,
          'Discard layout changes?',
          'Your saved layout will remain unchanged.',
        )) {
      return false;
    }
    if (!mounted) return false;
    store.cancel();
    return true;
  }

  Future<void> reset() async {
    if (await confirm(
      context,
      'Reset this screen?',
      'Replace this draft with the default widgets and arrangements? Save to apply the reset.',
    )) {
      if (mounted) store.reset();
    }
  }

  Future<void> configure(Json widgetDefinition) async {
    final settings = await showDialog<Json>(
      context: context,
      builder: (_) => WidgetConfiguration(
        widget: widgetDefinition,
        preferences: widget.preferences,
        history: widget.screenContext.startsWith('telemetry_history_'),
      ),
    );
    if (settings != null && mounted) {
      store.configure(widgetDefinition['widget_id'] as String, settings);
    }
  }

  Future<void> add() async {
    final type = await showDialog<String>(
      context: context,
      builder: (_) => _Catalog(store.catalog['types'] as Json),
    );
    if (type != null && mounted) store.add(type, size);
  }

  Future<void> resize(Json cell, Json definition) async {
    var w = cell['w'] as int, h = cell['h'] as int;
    final type = store.catalog['types'][definition['type']],
        columns = store.catalog['breakpoints'][size]['columns'] as int;
    final yes = await showDialog<bool>(
      context: context,
      builder: (context) => StatefulBuilder(
        builder: (context, setDialog) => AlertDialog(
          title: const Text('Resize widget'),
          content: SizedBox(
            width: 300,
            child: Column(
              mainAxisSize: MainAxisSize.min,
              children: [
                DropdownButtonFormField<int>(
                  initialValue: w,
                  decoration: const InputDecoration(
                    labelText: 'Width in columns',
                  ),
                  items: [
                    for (var n = type['min_w'] as int; n <= columns; n++)
                      DropdownMenuItem(value: n, child: Text('$n')),
                  ],
                  onChanged: (value) => setDialog(() => w = value!),
                ),
                DropdownButtonFormField<int>(
                  initialValue: h,
                  decoration: const InputDecoration(
                    labelText: 'Height in rows',
                  ),
                  items: [
                    for (
                      var n = type['min_h'] as int;
                      n <= store.catalog['max_height'];
                      n++
                    )
                      DropdownMenuItem(value: n, child: Text('$n')),
                  ],
                  onChanged: (value) => setDialog(() => h = value!),
                ),
              ],
            ),
          ),
          actions: [
            TextButton(
              onPressed: () => Navigator.pop(context, false),
              child: const Text('Cancel'),
            ),
            FilledButton(
              onPressed: () => Navigator.pop(context, true),
              child: const Text('Resize'),
            ),
          ],
        ),
      ),
    );
    if (yes == true && mounted) {
      store.move(cell['widget_id'] as String, size, {'w': w, 'h': h});
    }
  }

  Future<void> reviewConflict() async {
    try {
      final latest = await widget.api.request(
        'GET',
        '/layouts/${widget.screenContext}',
      );
      if (!mounted) return;
      if (await confirm(
        context,
        'Review layout conflict',
        'Saved revision ${latest['revision']} has ${(latest['document']['widgets'] as List).length} widgets. Your draft has ${(store.document['widgets'] as List).length}. Replace the whole saved layout with your draft?',
      )) {
        if (mounted) await store.save(expected: latest['revision'] as int);
      }
    } catch (failure) {
      if (mounted) setState(() => store.error = failure.toString());
    }
  }

  @override
  void dispose() {
    guard?.remove(this);
    setUnsavedChanges(false, owner: this);
    store.removeListener(changed);
    store.dispose();
    editorFocus.dispose();
    super.dispose();
  }

  Widget toolbar(Json definition, Json cell) => SizedBox(
    height: 40,
    child: Row(
      children: [
        Tooltip(
          message: 'Drag ${definition['settings']['title']}',
          child: Draggable<String>(
            maxSimultaneousDrags: store.saving ? 0 : 1,
            data: definition['widget_id'] as String,
            dragAnchorStrategy: pointerDragAnchorStrategy,
            onDragStarted: () {
              editorFocus.requestFocus();
              setState(() {
                drag = definition['widget_id'] as String;
                cancelledDrag = null;
              });
            },
            onDragEnd: (_) {
              if (mounted) {
                setState(() {
                  drag = null;
                  dragPointer = null;
                });
              }
            },
            feedback: Material(
              elevation: 5,
              borderRadius: BorderRadius.circular(8),
              child: Padding(
                padding: const EdgeInsets.all(12),
                child: Text(definition['settings']['title'] as String),
              ),
            ),
            child: Listener(
              onPointerDown: (event) => dragPointer = event.pointer,
              child: const SizedBox(
                width: 36,
                height: 40,
                child: Icon(Icons.drag_indicator),
              ),
            ),
          ),
        ),
        Expanded(
          child: TextButton(
            onPressed: store.saving ? null : () => resize(cell, definition),
            child: Text('${cell['w']} × ${cell['h']}'),
          ),
        ),
        PopupMenuButton<String>(
          enabled: !store.saving,
          tooltip: 'Widget menu ${definition['settings']['title']}',
          onSelected: (action) {
            final id = definition['widget_id'] as String;
            if (action == 'configure') unawaited(configure(definition));
            if (action == 'duplicate') {
              store.add(
                definition['type'] as String,
                size,
                duplicate: definition,
              );
            }
            if (action == 'remove') store.remove(id);
            if (action == 'up') {
              store.move(id, size, {'y': math.max(0, (cell['y'] as int) - 1)});
            }
            if (action == 'down') store.move(id, size, {'y': cell['y'] + 1});
            if (action == 'resize') unawaited(resize(cell, definition));
          },
          itemBuilder: (_) => [
            const PopupMenuItem(value: 'configure', child: Text('Configure')),
            const PopupMenuItem(value: 'duplicate', child: Text('Duplicate')),
            const PopupMenuItem(value: 'remove', child: Text('Remove')),
            PopupMenuItem(
              value: 'up',
              enabled: cell['y'] > 0,
              child: const Text('Move up'),
            ),
            const PopupMenuItem(value: 'down', child: Text('Move down')),
            const PopupMenuItem(value: 'resize', child: Text('Resize')),
          ],
        ),
      ],
    ),
  );
  @override
  Widget build(BuildContext context) {
    if (store.saved == null) {
      return Column(
        children: [
          if (store.loading) const LinearProgressIndicator(),
          if (store.error != null) ErrorNotice(store.error!, retry: load),
        ],
      );
    }
    return Shortcuts(
      shortcuts: {
        const SingleActivator(LogicalKeyboardKey.escape):
            const CancelLayoutDrag(),
      },
      child: Actions(
        actions: {
          CancelLayoutDrag: CallbackAction<CancelLayoutDrag>(
            onInvoke: (_) {
              if (drag != null) {
                setState(() {
                  cancelledDrag = drag;
                  if (dragPointer != null) {
                    GestureBinding.instance.cancelPointer(dragPointer!);
                  }
                  drag = null;
                });
              }
              return null;
            },
          ),
        },
        child: Focus(
          focusNode: editorFocus,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              Wrap(
                spacing: 8,
                runSpacing: 8,
                crossAxisAlignment: WrapCrossAlignment.center,
                children: [
                  if (!store.editing)
                    OutlinedButton.icon(
                      onPressed: store.begin,
                      icon: const Icon(Icons.dashboard_customize_outlined),
                      label: const Text('Edit screen'),
                    ),
                  if (store.editing) ...[
                    Text(
                      'Editing · $size · ${store.catalog['breakpoints'][size]['columns']} columns',
                    ),
                    FilledButton(
                      onPressed: store.saving ? null : () => store.save(),
                      child: Text(store.saving ? 'Saving…' : 'Save layout'),
                    ),
                    TextButton(
                      onPressed: store.saving ? null : () => confirmLeave(),
                      child: const Text('Cancel layout'),
                    ),
                    OutlinedButton.icon(
                      onPressed: store.saving ? null : add,
                      icon: const Icon(Icons.add),
                      label: const Text('Add widget'),
                    ),
                    TextButton(
                      onPressed: store.saving ? null : reset,
                      child: const Text('Reset screen'),
                    ),
                    if (store.canUndo)
                      TextButton(
                        onPressed: store.saving ? null : store.undo,
                        child: const Text('Undo remove'),
                      ),
                  ],
                ],
              ),
              if (store.notice != null) Text(store.notice!),
              if (store.error != null) ErrorNotice(store.error!),
              if (store.conflict)
                Wrap(
                  spacing: 8,
                  children: [
                    TextButton(
                      onPressed: store.saving ? null : () => store.load(),
                      child: const Text('Reload saved layout'),
                    ),
                    OutlinedButton(
                      onPressed: store.saving ? null : reviewConflict,
                      child: const Text('Review and retry'),
                    ),
                  ],
                ),
              const SizedBox(height: 12),
              if ((store.document['widgets'] as List).isEmpty)
                const Padding(
                  padding: EdgeInsets.all(24),
                  child: Text(
                    'This screen is empty. Add widgets in Edit screen.',
                  ),
                ),
              LayoutBuilder(
                builder: (context, bounds) {
                  final cells = arrangement(
                        store.document,
                        store.catalog,
                        size,
                      ),
                      columns =
                          store.catalog['breakpoints'][size]['columns'] as int;
                  final gap = (store.catalog['gap'] as num).toDouble(),
                      row = (store.catalog['row_height'] as num).toDouble();
                  final unit = (bounds.maxWidth + gap) / columns;
                  final rows = cells.fold<int>(
                    0,
                    (height, c) => math.max(height, c['y'] + c['h'] as int),
                  );
                  final height =
                      math.max(1, rows + (store.editing ? 2 : 0)) *
                          (row + gap) -
                      gap;
                  final definitions = {
                    for (final definition
                        in (store.document['widgets'] as List).cast<Json>())
                      definition['widget_id']: definition,
                  };
                  return DragTarget<String>(
                    onWillAcceptWithDetails: (details) =>
                        store.editing &&
                        !store.saving &&
                        definitions.containsKey(details.data),
                    onAcceptWithDetails: (details) {
                      if (details.data == cancelledDrag) return;
                      final box =
                          grid.currentContext!.findRenderObject() as RenderBox;
                      final offset = box.globalToLocal(details.offset);
                      store.move(details.data, size, {
                        'x': (offset.dx / unit).round(),
                        'y': (offset.dy / (row + gap)).round(),
                      });
                    },
                    builder: (context, candidates, rejected) => SizedBox(
                      key: grid,
                      width: bounds.maxWidth,
                      height: height,
                      child: Stack(
                        children: [
                          if (store.editing)
                            Positioned.fill(
                              child: DecoratedBox(
                                decoration: BoxDecoration(
                                  border: Border.all(
                                    color: candidates.isNotEmpty
                                        ? Theme.of(context).colorScheme.primary
                                        : Theme.of(context).dividerColor,
                                  ),
                                  borderRadius: BorderRadius.circular(8),
                                ),
                              ),
                            ),
                          for (final cell in cells)
                            Positioned(
                              key: ValueKey('cell-${cell['widget_id']}'),
                              left: cell['x'] * unit,
                              top: cell['y'] * (row + gap),
                              width: cell['w'] * unit - gap,
                              height: cell['h'] * (row + gap) - gap,
                              child: Container(
                                decoration: store.editing
                                    ? BoxDecoration(
                                        border: Border.all(
                                          color: Theme.of(context)
                                              .colorScheme
                                              .primary,
                                        ),
                                        borderRadius: BorderRadius.circular(10),
                                      )
                                    : null,
                                child: Column(
                                  children: [
                                    if (store.editing)
                                      toolbar(
                                        definitions[cell['widget_id']]!,
                                        cell,
                                      ),
                                    Expanded(
                                      child: ClipRect(
                                        child: SingleChildScrollView(
                                          child: renderWidget(
                                            context,
                                            definitions[cell['widget_id']]!,
                                          ),
                                        ),
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
                  );
                },
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _Catalog extends StatefulWidget {
  const _Catalog(this.types);
  final Json types;
  @override
  State<_Catalog> createState() => _CatalogState();
}

class _CatalogState extends State<_Catalog> {
  String query = '';
  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Add widget'),
    content: SizedBox(
      width: 420,
      height: 440,
      child: Column(
        children: [
          TextField(
            autofocus: true,
            decoration: const InputDecoration(labelText: 'Search widgets'),
            onChanged: (value) => setState(() => query = value.toLowerCase()),
          ),
          Expanded(
            child: ListView(
              children: [
                for (final entry in widget.types.entries)
                  if ((entry.value['label'] as String).toLowerCase().contains(
                    query,
                  ))
                    ListTile(
                      title: Text(entry.value['label'] as String),
                      onTap: () => Navigator.pop(context, entry.key),
                    ),
              ],
            ),
          ),
        ],
      ),
    ),
    actions: [
      TextButton(
        onPressed: () => Navigator.pop(context),
        child: const Text('Cancel'),
      ),
    ],
  );
}
