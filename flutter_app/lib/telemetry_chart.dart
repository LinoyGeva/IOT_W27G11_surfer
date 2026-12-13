import 'dart:math' as math;

import 'package:material_ui/material_ui.dart';
import 'package:flutter/foundation.dart';

import 'api.dart';
import 'telemetry_values.dart';

/// Bounded min/max envelopes; a missing bucket/value always breaks the line.
class TelemetryChart extends StatelessWidget {
  const TelemetryChart({
    super.key,
    required this.series,
    required this.colors,
    required this.metric,
    required this.speedUnit,
    required this.unit,
    required this.names,
    this.legend = true,
    this.cursor,
    this.onSeek,
  });
  final Map<String, Json> series;
  final Map<String, Color> colors;
  final Map<String, String> names;
  final String metric, speedUnit, unit;
  final bool legend;
  final DateTime? cursor;
  final ValueChanged<DateTime>? onSeek;
  @override
  Widget build(BuildContext context) {
    final count = series.values.fold<int>(
      0,
      (total, s) => total + (s['scanned_samples'] as int),
    );
    return Column(
      crossAxisAlignment: CrossAxisAlignment.start,
      children: [
        Text('$unit · min/max envelope · gaps retained'),
        if (count == 0)
          const SizedBox(
            height: 220,
            child: Center(child: Text('No samples in this window.')),
          )
        else
          Semantics(
            label:
                'Time chart, $unit. Min/max envelope with missing values and gaps. $count samples.',
            child: SizedBox(
              height: 220,
              width: double.infinity,
              child: LayoutBuilder(
                builder: (context, bounds) {
                  void seek(double x) {
                    if (series.isEmpty || onSeek == null) return;
                    final first = series.values.first;
                    final from = DateTime.parse(first['from'] as String),
                        to = DateTime.parse(first['to'] as String);
                    final fraction =
                        ((x - 54) / math.max(1, bounds.maxWidth - 66)).clamp(
                          0.0,
                          1.0,
                        );
                    onSeek!(
                      from.add(
                        Duration(
                          microseconds:
                              (to.difference(from).inMicroseconds * fraction)
                                  .round(),
                        ),
                      ),
                    );
                  }

                  return GestureDetector(
                    behavior: HitTestBehavior.opaque,
                    onTapDown: onSeek == null
                        ? null
                        : (event) => seek(event.localPosition.dx),
                    onHorizontalDragUpdate: onSeek == null
                        ? null
                        : (event) => seek(event.localPosition.dx),
                    child: RepaintBoundary(
                      child: CustomPaint(
                        painter: _ChartPainter(
                          series,
                          colors,
                          metric,
                          speedUnit,
                          Theme.of(context).colorScheme.onSurface,
                          Theme.of(context).dividerColor,
                          cursor,
                        ),
                      ),
                    ),
                  );
                },
              ),
            ),
          ),
        if (legend)
          Wrap(
            spacing: 16,
            runSpacing: 4,
            children: [
              for (final id in series.keys)
                Row(
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Icon(Icons.circle, size: 10, color: colors[id]),
                    const SizedBox(width: 6),
                    Flexible(child: Text(names[id] ?? id)),
                  ],
                ),
            ],
          ),
      ],
    );
  }
}

class _ChartPainter extends CustomPainter {
  _ChartPainter(
    this.series,
    this.colors,
    this.metric,
    this.speedUnit,
    this.foreground,
    this.grid,
    this.cursor,
  );
  final Map<String, Json> series;
  final Map<String, Color> colors;
  final String metric, speedUnit;
  final Color foreground, grid;
  final DateTime? cursor;
  double value(num n) => displayValue(n, metric, speedUnit, rawAngle: true);
  void text(Canvas canvas, String label, Offset offset) {
    final painter = TextPainter(
      text: TextSpan(
        text: label,
        style: TextStyle(fontSize: 11, color: foreground),
      ),
      textDirection: TextDirection.ltr,
    )..layout();
    painter.paint(canvas, offset);
  }

  @override
  void paint(Canvas canvas, Size size) {
    final all = <double>[];
    for (final s in series.values) {
      for (final b in s['buckets'] as List) {
        for (final key in ['min', 'max']) {
          if (b[key]?['value'] is num) all.add(value(b[key]['value'] as num));
        }
      }
    }
    if (all.isEmpty) {
      text(canvas, 'No valid measurements', const Offset(12, 24));
      return;
    }
    var low = all.reduce(math.min), high = all.reduce(math.max);
    if (high == low) {
      low -= 1;
      high += 1;
    }
    final plot = Rect.fromLTRB(
      54,
      12,
      math.max(55, size.width - 12),
      size.height - 32,
    );
    for (var i = 0; i < 3; i++) {
      final y = plot.top + i * plot.height / 2;
      canvas.drawLine(
        Offset(plot.left, y),
        Offset(plot.right, y),
        Paint()..color = grid,
      );
      text(
        canvas,
        (high - (high - low) * i / 2).toStringAsFixed(1),
        Offset(0, y - 6),
      );
    }
    for (final entry in series.entries) {
      final s = entry.value;
      final from = DateTime.parse(s['from'] as String).millisecondsSinceEpoch;
      final to = DateTime.parse(s['to'] as String).millisecondsSinceEpoch;
      Offset point(Json p) => Offset(
        plot.left +
            ((DateTime.parse(p['at'] as String).millisecondsSinceEpoch - from) /
                    math.max(1, to - from)) *
                plot.width,
        plot.bottom -
            (value(p['value'] as num) - low) / (high - low) * plot.height,
      );
      final color = colors[entry.key] ?? foreground;
      final line = Paint()
        ..color = color
        ..strokeWidth = 2;
      Offset? previous;
      DateTime? previousTime;
      for (final raw in s['buckets'] as List) {
        final b = raw as Json;
        if (b['min'] == null || b['max'] == null) {
          previous = null;
          previousTime = null;
          continue;
        }
        final min = point(b['min'] as Json), max = point(b['max'] as Json);
        if (b['has_gap'] == true) {
          canvas.drawCircle(min, 2, Paint()..color = color);
          canvas.drawCircle(max, 2, Paint()..color = color);
          previous = null;
          previousTime = null;
          continue;
        }
        canvas.drawLine(
          min,
          max,
          Paint()
            ..color = color.withValues(alpha: 0.45)
            ..strokeWidth = 3,
        );
        final first = b['first'] as Json, last = b['last'] as Json;
        final firstTime = DateTime.parse(first['at'] as String);
        final gap =
            previousTime == null ||
            firstTime.difference(previousTime).inMilliseconds >
                (s['max_gap_ms'] as num);
        if (b['has_gap'] == true ||
            first['value'] == null ||
            last['value'] == null) {
          previous = null;
          previousTime = null;
          continue;
        }
        if (previous != null && !gap) {
          canvas.drawLine(previous, point(first), line);
        }
        canvas.drawLine(point(first), point(last), line);
        canvas.drawCircle(point(last), 2, Paint()..color = color);
        previous = point(last);
        previousTime = DateTime.parse(last['at'] as String);
      }
      if (entry.key == series.keys.first) {
        if (cursor != null) {
          final x =
              plot.left +
              (cursor!.millisecondsSinceEpoch - from) /
                  math.max(1, to - from) *
                  plot.width;
          if (x >= plot.left && x <= plot.right) {
            canvas.drawLine(
              Offset(x, plot.top),
              Offset(x, plot.bottom),
              Paint()
                ..color = foreground
                ..strokeWidth = 1.5,
            );
          }
        }
        String clock(int millis) => DateTime.fromMillisecondsSinceEpoch(
          millis,
          isUtc: true,
        ).toIso8601String().substring(11, 19);
        text(canvas, '${clock(from)} UTC', Offset(plot.left, plot.bottom + 10));
        text(
          canvas,
          '${clock(to)} UTC',
          Offset(math.max(plot.left, plot.right - 92), plot.bottom + 10),
        );
      }
    }
  }

  @override
  bool shouldRepaint(covariant _ChartPainter old) =>
      old.metric != metric ||
      old.speedUnit != speedUnit ||
      old.foreground != foreground ||
      old.grid != grid ||
      old.cursor != cursor ||
      !mapEquals(old.colors, colors) ||
      !mapEquals(old.series, series);
}
