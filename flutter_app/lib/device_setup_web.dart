import 'dart:async';
import 'dart:js_interop';
import 'dart:typed_data';

import 'device_setup_transport.dart';

@JS('navigator')
external _Navigator get _navigator;
@JS('isSecureContext')
external bool get _secure;

extension type _Navigator(JSObject _) implements JSObject {
  external _Bluetooth? get bluetooth;
}

extension type _Bluetooth(JSObject _) implements JSObject {
  external JSPromise<_Device> requestDevice(JSObject options);
}

extension type _Device(JSObject _) implements JSObject {
  external _Gatt? get gatt;
  external void addEventListener(String event, JSFunction callback);
  external void removeEventListener(String event, JSFunction callback);
}

extension type _Gatt(JSObject _) implements JSObject {
  external JSPromise<_Gatt> connect();
  external void disconnect();
  external JSPromise<_Service> getPrimaryService(String uuid);
}

extension type _Service(JSObject _) implements JSObject {
  external JSPromise<_Characteristic> getCharacteristic(String uuid);
}

extension type _Characteristic(JSObject _) implements JSObject {
  external JSPromise<JSDataView> readValue();
  external JSPromise<JSAny?> writeValueWithResponse(JSUint8Array value);
  external JSPromise<JSAny?> startNotifications();
}

DeviceSetupTransport createDeviceSetupTransport() => _WebSetup();

class _WebSetup extends DeviceSetupTransport {
  _Device? _device;
  _Characteristic? _command, _state;
  JSFunction? _disconnected;
  var _generation = 0;
  var _tail = Future<void>.value();
  @override
  bool get supported => _secure && _navigator.bluetooth != null;

  Future<T> _serial<T>(Future<T> Function(int generation) action) {
    final result = Completer<T>();
    final generation = _generation;
    _tail = _tail.then((_) async {
      if (generation != _generation) {
        result.completeError(const DeviceSetupException('DISCONNECTED'));
        return;
      }
      try {
        final value = await action(generation)
            .timeout(const Duration(seconds: 60));
        if (generation != _generation) {
          throw const DeviceSetupException('DISCONNECTED');
        }
        result.complete(value);
      } on TimeoutException {
        if (generation == _generation) disconnect();
        result.completeError(const DeviceSetupException('TIMEOUT'));
      } on DeviceSetupException catch (error) {
        result.completeError(error);
      } catch (_) {
        result.completeError(const DeviceSetupException('CONNECTION_FAILED'));
      }
    });
    return result.future;
  }

  @override
  Future<Map<String, dynamic>> connect() {
    if (!supported) {
      return Future.error(const DeviceSetupException('UNSUPPORTED_BROWSER'));
    }
    // requestDevice must execute in the button's user gesture, not a queued microtask.
    final choice = _navigator.bluetooth!
        .requestDevice(
          {
                'filters': [
                  {
                    'services': [setupService],
                  },
                ],
              }.jsify()
              as JSObject,
        )
        .toDart;
    return _serial((generation) async {
      final device = await choice;
      if (generation != _generation) {
        throw const DeviceSetupException('DISCONNECTED');
      }
      _device = device;
      final callback = ((JSAny? _) {
        if (_device == device && generation == _generation) {
          disconnect();
          onDisconnect?.call();
        }
      }).toJS;
      _disconnected = callback;
      device.addEventListener('gattserverdisconnected', callback);
      try {
        final gatt = await device.gatt!.connect().toDart;
        if (generation != _generation) {
          gatt.disconnect();
          throw const DeviceSetupException('DISCONNECTED');
        }
        final service = await gatt.getPrimaryService(setupService).toDart;
        final info = await service.getCharacteristic(setupInfo).toDart;
        final command = await service.getCharacteristic(setupCommand).toDart;
        final state = await service.getCharacteristic(setupState).toDart;
        final value = setupJson(_bytes(await info.readValue().toDart));
        _ensure(generation);
        if (value['wire_version'] != 1) {
          throw const DeviceSetupException('UNSUPPORTED_VERSION');
        }
        _command = command;
        _state = state;
        return value;
      } catch (_) {
        if (generation == _generation) disconnect();
        rethrow;
      }
    });
  }

  @override
  Future<Map<String, dynamic>> authorize() => _serial((generation) async {
    if (_state == null) throw const DeviceSetupException('DISCONNECTED');
    await _state!
        .startNotifications()
        .toDart; // Android enforces authenticated pairing.
    return _snapshot(generation);
  });

  @override
  Future<Map<String, dynamic>> send(Map<String, dynamic> command) =>
      _serial((generation) async {
        for (final frame in setupCommandFrames(command)) {
          await _write(frame, generation);
        }
        return _snapshot(generation);
      });
  @override
  Future<Map<String, dynamic>> refresh() => _serial(_snapshot);

  @override
  Future<Map<String, dynamic>> diagnostics(int after) =>
      _serial((generation) async {
        if (after < 0 || after > 1000000000) {
          throw const DeviceSetupException('INVALID_REQUEST');
        }
        final command = Uint8List(5)..[0] = 4;
        ByteData.sublistView(command).setUint32(1, after, Endian.little);
        await _write(command, generation);
        return _readPages(generation);
      });

  void _ensure(int generation) {
    if (generation != _generation) {
      throw const DeviceSetupException('DISCONNECTED');
    }
  }

  Future<void> _write(Uint8List bytes, int generation) async {
    _ensure(generation);
    final characteristic = _command;
    if (characteristic == null) {
      throw const DeviceSetupException('DISCONNECTED');
    }
    await characteristic.writeValueWithResponse(bytes.toJS).toDart;
    _ensure(generation);
  }

  Future<Map<String, dynamic>> _snapshot(int generation) async {
    _ensure(generation);
    final state = _state;
    if (state == null) throw const DeviceSetupException('DISCONNECTED');
    await _write(Uint8List.fromList([2]), generation);
    return _readPages(generation);
  }

  Future<Map<String, dynamic>> _readPages(int generation) async {
    _ensure(generation);
    final state = _state;
    if (state == null) throw const DeviceSetupException('DISCONNECTED');
    final first = SetupPage(_bytes(await state.readValue().toDart));
    if (first.offset != 0) throw const DeviceSetupException('INVALID_REPLY');
    final bytes = Uint8List(first.total)
      ..setRange(0, first.data.length, first.data);
    var offset = first.data.length;
    while (offset < bytes.length) {
      await _write(
        Uint8List.fromList([3, offset & 255, offset >> 8]),
        generation,
      );
      final page = SetupPage(_bytes(await state.readValue().toDart));
      if (page.total != first.total || page.offset != offset) {
        throw const DeviceSetupException('INVALID_REPLY');
      }
      bytes.setRange(offset, offset + page.data.length, page.data);
      offset += page.data.length;
    }
    return setupJson(bytes);
  }

  Uint8List _bytes(JSDataView view) {
    final data = view.toDart;
    return Uint8List.fromList(
      data.buffer.asUint8List(data.offsetInBytes, data.lengthInBytes),
    );
  }

  @override
  void disconnect() {
    _generation++;
    _tail = Future<void>.value();
    final device = _device;
    final listener = _disconnected;
    _device = null;
    _disconnected = null;
    _command = null;
    _state = null;
    if (device != null && listener != null) {
      device.removeEventListener('gattserverdisconnected', listener);
    }
    device?.gatt?.disconnect();
  }
}
