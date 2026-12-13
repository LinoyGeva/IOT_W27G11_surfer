import 'dart:js_interop';

@JS('Intl.DateTimeFormat')
extension type _Formatter._(JSObject _) implements JSObject {
  external _Formatter(String locale, JSObject options);
  external JSArray<JSObject> formatToParts(JSObject date);
}

@JS('Date')
extension type _Date._(JSObject _) implements JSObject {
  external _Date(double milliseconds);
}

extension type _Part(JSObject _) implements JSObject {
  external String get type;
  external String get value;
}

DateTime wallTime(DateTime utc, String timezone) {
  final formatter = _Formatter(
    'en-GB',
    {
          'timeZone': timezone,
          'year': 'numeric',
          'month': '2-digit',
          'day': '2-digit',
          'hour': '2-digit',
          'minute': '2-digit',
          'second': '2-digit',
          'hourCycle': 'h23',
        }.jsify()
        as JSObject,
  );
  final parts = {
    for (final raw
        in formatter
            .formatToParts(_Date(utc.millisecondsSinceEpoch.toDouble()))
            .toDart)
      _Part(raw).type: _Part(raw).value,
  };
  return DateTime.utc(
    int.parse(parts['year']!),
    int.parse(parts['month']!),
    int.parse(parts['day']!),
    int.parse(parts['hour']!),
    int.parse(parts['minute']!),
    int.parse(parts['second']!),
  );
}
