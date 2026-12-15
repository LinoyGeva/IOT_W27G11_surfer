import 'api.dart';

const historyStreams = ['atlas', 'heart_rate', 'motion'];

class RecordedSample {
  RecordedSample(this.data)
    : at = DateTime.parse(data['received_at'] as String),
      id = data['sample_id'] as String;
  final Json data;
  final DateTime at;
  final String id;
  Json reading(Json metric) {
    dynamic value = data;
    for (final field in (metric['field'] as String).split('.')) {
      value = value is Map ? value[field] : null;
    }
    return value == null
        ? {'value': null, 'availability': 'missing'}
        : value is num && value.isFinite
        ? {'value': value, 'availability': 'available'}
        : {'value': null, 'availability': 'invalid'};
  }
}

class RecordedSession {
  RecordedSession(this.version, Map<String, List<Json>> raw)
    : streams = {
        for (final stream in historyStreams)
          stream: (raw[stream] ?? []).map(RecordedSample.new).toList()
            ..sort((a, b) {
              final time = a.at.compareTo(b.at);
              return time == 0 ? a.id.compareTo(b.id) : time;
            }),
      };
  final String version;
  final Map<String, List<RecordedSample>> streams;
  int get length => streams.values.fold(0, (n, rows) => n + rows.length);
  int before(List<RecordedSample> rows, DateTime at) {
    var low = 0, high = rows.length;
    while (low < high) {
      final mid = (low + high) ~/ 2;
      if (rows[mid].at.isAfter(at)) {
        high = mid;
      } else {
        low = mid + 1;
      }
    }
    return low - 1;
  }

  Json snapshot(DateTime at, Json metrics, Json policy) {
    final latest = <String, RecordedSample?>{};
    final status = <String, Json>{};
    for (final stream in historyStreams) {
      final rows = streams[stream]!, index = before(streams[stream]!, at);
      final row = index < 0 ? null : rows[index];
      latest[stream] = row;
      final age = row == null ? null : at.difference(row.at).inMilliseconds;
      status[stream] = {
        'sample_id': row?.id,
        'observed_at': row?.at.toIso8601String(),
        'age_ms': age,
        'freshness': age == null
            ? 'never'
            : age <= (policy[stream]['fresh_ms'] as num)
            ? 'fresh'
            : age <= (policy[stream]['stale_ms'] as num)
            ? 'delayed'
            : 'stale',
        if (stream == 'motion') ...{
          'source_timestamp_ns': row?.data['source_timestamp_ns'],
          'source_clock': row?.data['source_clock'],
        },
      };
    }
    return {
      'as_of': at.toIso8601String(),
      'streams': status,
      'metrics': {
        for (final entry in metrics.entries)
          entry.key: {
            ...?latest[entry.value['stream']]?.reading(entry.value as Json),
            if (latest[entry.value['stream']] == null) ...{
              'value': null,
              'availability': 'missing',
            },
            if (status[entry.value['stream']]!['freshness'] == 'stale') ...{
              'value': null,
              'availability': 'stale',
            },
            'sample_id': latest[entry.value['stream']]?.id,
            'observed_at': latest[entry.value['stream']]?.at.toIso8601String(),
            'unit': entry.value['storage_unit'],
          },
      },
    };
  }

  DateTime? step(DateTime at, DateTime from, DateTime to, bool next) {
    for (final stream in historyStreams) {
      final rows = streams[stream]!;
      if (!rows.any((row) => !row.at.isBefore(from) && !row.at.isAfter(to))) {
        continue;
      }
      if (next) {
        final index = before(rows, at) + 1;
        return index < rows.length && !rows[index].at.isAfter(to)
            ? rows[index].at
            : null;
      }
      // Strictly earlier instants; equal-time samples share one UTC cursor.
      var index = before(rows, at);
      while (index >= 0 && !rows[index].at.isBefore(at)) {
        index--;
      }
      return index >= 0 && !rows[index].at.isBefore(from)
          ? rows[index].at
          : null;
    }
    return null;
  }

  Json series(
    String key,
    Json metric,
    DateTime from,
    DateTime to,
    Json policy,
  ) {
    final span = to.difference(from).inMicroseconds;
    final count = span < 300 ? (span < 1 ? 1 : span) : 300;
    final buckets = List<Json>.generate(
      count,
      (i) => {
        'from': from
            .add(Duration(microseconds: span * i ~/ count))
            .toIso8601String(),
        'to': from
            .add(Duration(microseconds: span * (i + 1) ~/ count))
            .toIso8601String(),
        'first': null,
        'last': null,
        'min': null,
        'max': null,
        'count': 0,
        'has_gap': false,
      },
    );
    var scanned = 0;
    DateTime? previous;
    for (final row in streams[metric['stream']]!) {
      if (row.at.isBefore(from)) continue;
      if (row.at.isAfter(to)) break;
      final value = row.reading(metric)['value'] as num?;
      final point = {
        'at': row.at.toIso8601String(),
        'value': value,
        'sample_id': row.id,
      };
      final index = span == 0
          ? 0
          : (row.at.difference(from).inMicroseconds * count ~/ span).clamp(
              0,
              count - 1,
            );
      final bucket = buckets[index];
      scanned++;
      bucket['first'] ??= point;
      bucket['last'] = point;
      bucket['count'] = (bucket['count'] as int) + 1;
      if (value == null ||
          previous != null &&
              row.at.difference(previous).inMilliseconds >
                  (policy[metric['stream']]['stale_ms'] as num)) {
        bucket['has_gap'] = true;
      }
      previous = row.at;
      if (value != null) {
        if (bucket['min'] == null || value < (bucket['min']['value'] as num)) {
          bucket['min'] = point;
        }
        if (bucket['max'] == null || value > (bucket['max']['value'] as num)) {
          bucket['max'] = point;
        }
      }
    }
    return {
      'metric': key,
      'unit': metric['storage_unit'],
      'from': from.toIso8601String(),
      'to': to.toIso8601String(),
      'aggregation': 'min_max_first_last',
      'max_gap_ms': policy[metric['stream']]['stale_ms'],
      'scanned_samples': scanned,
      'buckets': buckets,
    };
  }
}
