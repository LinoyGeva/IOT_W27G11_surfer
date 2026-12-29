import 'dart:convert';
import 'dart:typed_data';

const setupService = '47b10001-76c1-4d45-a4e4-66a8ea62d185';
const setupInfo = '47b10002-76c1-4d45-a4e4-66a8ea62d185';
const setupState = '47b10003-76c1-4d45-a4e4-66a8ea62d185';
const setupCommand = '47b10004-76c1-4d45-a4e4-66a8ea62d185';

class DeviceSetupException implements Exception {
  const DeviceSetupException(this.code);
  final String code;
  @override
  String toString() => 'Device setup: $code';
}

abstract class DeviceSetupTransport {
  bool get supported;
  void Function()? onDisconnect;
  Future<Map<String, dynamic>> connect();
  Future<Map<String, dynamic>> authorize();
  Future<Map<String, dynamic>> send(Map<String, dynamic> command);
  Future<Map<String, dynamic>> refresh();
  Future<Map<String, dynamic>> diagnostics(int after) =>
      Future.error(const DeviceSetupException('DIAGNOSTICS_UNAVAILABLE'));
  void disconnect();
}

/// Compact framed commands; 20-byte writes fit the minimum ATT MTU of 23.
List<Uint8List> setupCommandFrames(Map<String, dynamic> command) {
  final bytes = utf8.encode(jsonEncode(command));
  if (bytes.isEmpty || bytes.length > 4096) {
    throw const DeviceSetupException('INVALID_REQUEST');
  }
  final frame = Uint8List(bytes.length + 3);
  frame[0] = 1;
  ByteData.sublistView(frame).setUint16(1, bytes.length, Endian.little);
  frame.setRange(3, frame.length, bytes);
  return [
    for (var offset = 0; offset < frame.length; offset += 20)
      Uint8List.fromList(
        frame.sublist(offset, (offset + 20).clamp(0, frame.length)),
      ),
  ];
}

class SetupPage {
  SetupPage(Uint8List bytes) {
    if (bytes.length < 6 || bytes[0] != 1) {
      throw const DeviceSetupException('INVALID_REPLY');
    }
    final header = ByteData.sublistView(bytes);
    total = header.getUint16(1, Endian.little);
    offset = header.getUint16(3, Endian.little);
    data = Uint8List.fromList(bytes.sublist(5));
    if (total < 1 ||
        total > 8192 ||
        data.length > 384 ||
        offset >= total ||
        offset + data.length > total) {
      throw const DeviceSetupException('INVALID_REPLY');
    }
  }
  late final int total, offset;
  late final Uint8List data;
}

Map<String, dynamic> setupJson(Uint8List bytes) {
  try {
    final value = jsonDecode(utf8.decode(bytes));
    if (value is! Map<String, dynamic> || value['version'] != 1) {
      throw const FormatException();
    }
    return value;
  } catch (_) {
    throw const DeviceSetupException('INVALID_REPLY');
  }
}
