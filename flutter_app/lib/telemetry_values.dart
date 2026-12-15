import 'api.dart';
import 'preferences.dart';

String freshness(Json status, Json policy, DateTime cursor) {
  if (status['observed_at'] == null) return 'never';
  final age = cursor
      .difference(DateTime.parse(status['observed_at'] as String))
      .inMilliseconds;
  if (age < -(policy['future_tolerance_ms'] as num)) return 'timing issue';
  if (age <= (policy['fresh_ms'] as num)) return 'fresh';
  if (age <= (policy['stale_ms'] as num)) return 'delayed';
  return 'stale';
}

double displayValue(
  num value,
  String metric,
  String speedUnit, {
  bool rawAngle = false,
}) {
  var result = value.toDouble();
  if (metric == 'speed') {
    if (speedUnit == 'kmh') result *= 3.6;
    if (speedUnit == 'knt') result *= 3600 / 1852;
  }
  if (!rawAngle && (metric == 'heel' || metric == 'trim')) {
    result = (result + 180) % 360 - 180;
  }
  return result;
}

String displayUnit(
  String metric,
  Json definition,
  PreferencesStore preferences, {
  String? unit,
}) => unit != null
    ? ({'mps': 'm/s', 'kmh': 'km/h', 'knt': 'knt'}[unit] ?? unit)
    : metric == 'speed'
    ? {'mps': 'm/s', 'kmh': 'km/h', 'knt': 'knt'}[preferences.speedUnit]!
    : definition['storage_unit'] as String;
String formattedReading(
  Json reading,
  String metric,
  PreferencesStore preferences, {
  int? precision,
  String? unit,
}) {
  final value = reading['value'];
  if (reading['availability'] != 'available' ||
      value is! num ||
      !value.isFinite) {
    return '—';
  }
  final decimals =
      precision ??
      (preferences.saved['data_preferences']['precision_by_metric'][metric]
                  as int? ??
              1)
          .clamp(0, 3);
  return displayValue(
    value,
    metric,
    unit ?? preferences.speedUnit,
  ).toStringAsFixed(decimals);
}

String availabilityLabel(Json reading) => reading['sample_id'] == null
    ? 'Never received'
    : {
            'missing': 'Missing in newest sample',
            'invalid': 'Invalid value',
            'timing_issue': 'Timing issue',
            'stale': 'No recent sample at playback time',
          }[reading['availability']] ??
          'Latest recorded value';
