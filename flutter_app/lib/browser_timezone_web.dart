import 'dart:js_interop';

@JS('Intl.DateTimeFormat')
extension type BrowserDateTimeFormat._(JSObject _) implements JSObject {
  external BrowserDateTimeFormat();
  external TimezoneOptions resolvedOptions();
}

extension type TimezoneOptions._(JSObject _) implements JSObject {
  external String get timeZone;
}

String browserTimezone() {
  try {
    return BrowserDateTimeFormat().resolvedOptions().timeZone;
  } catch (_) {
    return 'UTC';
  }
}
