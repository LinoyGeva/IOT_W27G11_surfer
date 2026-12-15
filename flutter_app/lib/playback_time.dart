import 'wall_time_utc.dart'
    if (dart.library.js_interop) 'wall_time_web.dart'
    as zone;

/// Local wall times must map to exactly one instant. An explicit ISO offset
/// resolves an ambiguous DST time; gaps are never silently normalized.
DateTime parsePlaybackTime(
  String input,
  String timezone, {
  DateTime Function(DateTime, String)? wallTime,
}) {
  final text = input.trim();
  final fraction = RegExp(r'^(.*:\d{2})\.(\d{1,9})(Z|[+-]\d{2}:\d{2})$')
      .firstMatch(text);
  if (fraction != null) {
    final base = parsePlaybackTime(
      '${fraction.group(1)}${fraction.group(3)}',
      timezone,
      wallTime: wallTime,
    );
    return base.add(
      Duration(
        microseconds: int.parse(
          fraction.group(2)!.padRight(6, '0').substring(0, 6),
        ),
      ),
    );
  }

  final match = RegExp(
    r'^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2}):(\d{2})(Z|[+-]\d{2}:\d{2})?$',
  ).firstMatch(text);
  if (match == null) {
    throw const FormatException(
      'Use YYYY-MM-DD HH:mm:ss, optionally with Z or an offset.',
    );
  }
  final parts = [for (var i = 1; i <= 6; i++) int.parse(match.group(i)!)];
  final wall = DateTime.utc(
    parts[0],
    parts[1],
    parts[2],
    parts[3],
    parts[4],
    parts[5],
  );
  if ([
        wall.year,
        wall.month,
        wall.day,
        wall.hour,
        wall.minute,
        wall.second,
      ].join(',') !=
      parts.join(',')) {
    throw const FormatException('Enter a valid full date and time.');
  }
  if (match.group(7) != null) {
    final offset = match.group(7)!;
    if (offset != 'Z' &&
        (int.parse(offset.substring(1, 3)) > 23 ||
            int.parse(offset.substring(4)) > 59)) {
      throw const FormatException('Enter a valid UTC offset.');
    }
    return DateTime.parse(text.replaceFirst(' ', 'T')).toUtc();
  }
  final convert = wallTime ?? zone.wallTime;
  final matches = <DateTime>{};
  for (var hour = -36; hour <= 36; hour += 6) {
    final probe = wall.add(Duration(hours: hour));
    final offset = convert(probe, timezone).difference(probe);
    final candidate = wall.subtract(offset);
    if (convert(candidate, timezone) == wall) matches.add(candidate);
  }
  if (matches.isEmpty) {
    throw const FormatException(
      'This local time does not exist in the selected timezone.',
    );
  }
  if (matches.length != 1) {
    throw const FormatException(
      'This local time occurs twice. Add an explicit UTC offset.',
    );
  }
  return matches.single;
}
