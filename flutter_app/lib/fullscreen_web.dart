import 'dart:js_interop';

@JS('document')
external _Document get _document;

extension type _Document._(JSObject _) implements JSObject {
  external JSObject? get fullscreenElement;
  external _Element get documentElement;
  external JSPromise<JSAny?> exitFullscreen();
}

extension type _Element._(JSObject _) implements JSObject {
  external JSPromise<JSAny?> requestFullscreen();
}

Future<void> toggleFullscreen() async {
  if (_document.fullscreenElement == null) {
    await _document.documentElement.requestFullscreen().toDart;
  } else {
    await _document.exitFullscreen().toDart;
  }
}
