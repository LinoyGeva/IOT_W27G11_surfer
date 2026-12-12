import 'dart:js_interop';

@JS('window.addEventListener')
external void addListener(String type, JSFunction listener);
@JS('window.removeEventListener')
external void removeListener(String type, JSFunction listener);

extension type UnloadEvent._(JSObject _) implements JSObject {
  external void preventDefault();
  external set returnValue(String value);
}

final _listener = ((JSObject event) {
  final unload = UnloadEvent._(event);
  unload.preventDefault();
  unload.returnValue = '';
}).toJS;
bool _registered = false;
void setUnsavedChanges(bool dirty) {
  if (dirty == _registered) return;
  if (dirty) {
    addListener('beforeunload', _listener);
  } else {
    removeListener('beforeunload', _listener);
  }
  _registered = dirty;
}
