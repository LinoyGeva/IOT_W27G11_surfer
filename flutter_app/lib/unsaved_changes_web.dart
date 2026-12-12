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
final _owners = <Object>{};
const _defaultOwner = 'settings';
void setUnsavedChanges(bool dirty, {Object? owner}) {
  if (dirty) {
    _owners.add(owner ?? _defaultOwner);
  } else {
    _owners.remove(owner ?? _defaultOwner);
  }
  dirty = _owners.isNotEmpty;
  if (dirty == _registered) return;
  if (dirty) {
    addListener('beforeunload', _listener);
  } else {
    removeListener('beforeunload', _listener);
  }
  _registered = dirty;
}
