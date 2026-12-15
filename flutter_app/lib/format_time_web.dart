import 'dart:js_interop';

@JS('Intl.DateTimeFormat')
extension type _Formatter._(JSObject _) implements JSObject {
  external _Formatter(String locale, JSObject options);
  external String format(JSObject date);
}

@JS('Date')
extension type _Date._(JSObject _) implements JSObject {
  external _Date(double milliseconds);
}

String formatTime(String timestamp, String timezone) {
  try {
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
            'hour12': false,
            'timeZoneName': 'shortOffset',
          }.jsify()
          as JSObject,
    );
    return '${formatter.format(_Date(DateTime.parse(timestamp).millisecondsSinceEpoch.toDouble()))} · $timezone';
  } catch (_) {
    return '${DateTime.parse(timestamp).toUtc().toIso8601String()} (UTC)';
  }
}
