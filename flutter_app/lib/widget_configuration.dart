import 'package:material_ui/material_ui.dart';

import 'api.dart';
import 'preferences.dart';

class WidgetConfiguration extends StatefulWidget {
  const WidgetConfiguration({
    super.key,
    required this.widget,
    required this.preferences,
    this.history = false,
  });
  final Json widget;
  final PreferencesStore preferences;
  final bool history;
  @override
  State<WidgetConfiguration> createState() => _WidgetConfigurationState();
}

class _WidgetConfigurationState extends State<WidgetConfiguration> {
  late final settings = copyJson(widget.widget['settings'] as Json);
  late final title = TextEditingController(text: settings['title'] as String);
  String? error;
  Json get metrics => widget.preferences.options['metrics'] as Json;
  @override
  void dispose() {
    title.dispose();
    super.dispose();
  }

  Widget dropdown(
    String label,
    dynamic value,
    Map<dynamic, String> items,
    ValueChanged<dynamic> change,
  ) => Padding(
    padding: const EdgeInsets.symmetric(vertical: 8),
    child: DropdownButtonFormField<dynamic>(
      key: ValueKey('$label-$value'),
      initialValue: value ?? '',
      isExpanded: true,
      decoration: InputDecoration(labelText: label),
      items: [
        for (final e in items.entries)
          DropdownMenuItem(value: e.key, child: Text(e.value)),
      ],
      onChanged: change,
    ),
  );
  Widget ordered(String field, Map<String, String> options) {
    final selected = (settings[field] as List).cast<String>();
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        for (var i = 0; i < selected.length; i++)
          Row(
            children: [
              Expanded(child: Text(options[selected[i]]!)),
              IconButton(
                tooltip: 'Move ${options[selected[i]]} up',
                onPressed: i == 0
                    ? null
                    : () => setState(() {
                        final item = selected.removeAt(i);
                        selected.insert(i - 1, item);
                        settings[field] = selected;
                      }),
                icon: const Icon(Icons.arrow_upward),
              ),
              IconButton(
                tooltip: 'Move ${options[selected[i]]} down',
                onPressed: i == selected.length - 1
                    ? null
                    : () => setState(() {
                        final item = selected.removeAt(i);
                        selected.insert(i + 1, item);
                        settings[field] = selected;
                      }),
                icon: const Icon(Icons.arrow_downward),
              ),
            ],
          ),
        for (final option in options.entries)
          CheckboxListTile(
            contentPadding: EdgeInsets.zero,
            title: Text(option.value),
            value: selected.contains(option.key),
            onChanged: (value) => setState(() {
              if (value == true) {
                selected.add(option.key);
              } else {
                selected.remove(option.key);
              }
              settings[field] = selected;
            }),
          ),
      ],
    );
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Configure widget'),
    content: SizedBox(
      width: 440,
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            TextField(
              controller: title,
              maxLength: 80,
              decoration: InputDecoration(labelText: 'Title', errorText: error),
            ),
            if (settings.containsKey('metric'))
              dropdown(
                'Metric',
                settings['metric'],
                {
                  for (final e in metrics.entries)
                    e.key: e.value['label'] as String,
                },
                (value) => setState(() {
                  settings['metric'] = value;
                  settings['unit'] = null;
                }),
              ),
            if (settings.containsKey('source'))
              dropdown('Source', settings['source'], {
                if (widget.widget['type'] == 'time_chart' ||
                    widget.widget['type'] == 'values_table')
                  'selection': 'All selected surfers',
                'focus': 'Focused surfer',
                for (var n = 1; n <= 4; n++) 'slot_$n': 'Selection slot $n',
              }, (value) => setState(() => settings['source'] = value)),
            if (settings.containsKey('precision'))
              dropdown('Decimal places', settings['precision'], {
                for (var n = 0; n <= 3; n++) n: '$n',
              }, (value) => setState(() => settings['precision'] = value)),
            if (settings.containsKey('unit'))
              dropdown(
                'Unit override',
                settings['unit'] ?? '',
                {
                  '': 'Use my default',
                  for (final unit
                      in metrics[settings['metric']]['display_units'] as List)
                    unit: unit == 'kmh'
                        ? 'km/h'
                        : unit == 'mps'
                        ? 'm/s'
                        : unit as String,
                },
                (value) => setState(
                  () => settings['unit'] = value == '' ? null : value,
                ),
              ),
            if (settings.containsKey('window_minutes') && widget.history)
              const Text('History charts show the full recorded range.'),
            if (settings.containsKey('window_minutes') && !widget.history)
              dropdown('Time window', settings['window_minutes'], {
                1: '1 minute',
                5: '5 minutes',
                15: '15 minutes',
              }, (value) => setState(() => settings['window_minutes'] = value)),
            if (settings.containsKey('legend'))
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('Show legend'),
                value: settings['legend'] as bool,
                onChanged: (value) =>
                    setState(() => settings['legend'] = value),
              ),
            if (settings.containsKey('metrics')) ...[
              const Text('Visible metrics · order above, checklist below'),
              ordered('metrics', {
                for (final e in metrics.entries)
                  e.key: e.value['label'] as String,
              }),
            ],
            if (settings.containsKey('visible_columns')) ...[
              const Text('Visible log columns'),
              ordered(
                'visible_columns',
                Map<String, String>.from(
                  widget.preferences.options['log_columns'] as Json,
                ),
              ),
              dropdown(
                'Sort field',
                settings['sort_field'],
                Map<String, String>.from(
                  widget.preferences.options['log_columns'] as Json,
                ),
                (value) => setState(() => settings['sort_field'] = value),
              ),
              dropdown('Sort direction', settings['sort_direction'], {
                'asc': 'Oldest first',
                'desc': 'Newest first',
              }, (value) => setState(() => settings['sort_direction'] = value)),
              Wrap(
                spacing: 8,
                children: [
                  for (final level in [
                    'DEBUG',
                    'INFO',
                    'WARN',
                    'ERROR',
                    'UNKNOWN',
                  ])
                    FilterChip(
                      label: Text(level),
                      selected: (settings['level_filters'] as List).contains(
                        level,
                      ),
                      onSelected: (value) => setState(() {
                        final levels = settings['level_filters'] as List;
                        if (value) {
                          levels.add(level);
                        } else {
                          levels.remove(level);
                        }
                      }),
                    ),
                ],
              ),
              SwitchListTile(
                contentPadding: EdgeInsets.zero,
                title: const Text('Wrap messages'),
                value: settings['wrap_messages'] as bool,
                onChanged: (value) =>
                    setState(() => settings['wrap_messages'] = value),
              ),
            ],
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
        onPressed: () {
          if (title.text.trim().isEmpty ||
              (settings['metrics'] as List?)?.isEmpty == true ||
              (settings['visible_columns'] as List?)?.isEmpty == true) {
            setState(
              () => error = 'Enter a title and select at least one column.',
            );
            return;
          }
          settings['title'] = title.text.trim();
          Navigator.pop(context, settings);
        },
        child: const Text('Apply to draft'),
      ),
    ],
  );
}
