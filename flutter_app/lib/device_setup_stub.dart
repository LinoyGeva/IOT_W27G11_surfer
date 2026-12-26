import 'device_setup_transport.dart';

DeviceSetupTransport createDeviceSetupTransport() => _Unavailable();

class _Unavailable extends DeviceSetupTransport {
  @override
  bool get supported => false;
  @override
  Future<Map<String, dynamic>> connect() async =>
      throw const DeviceSetupException('UNSUPPORTED_BROWSER');
  @override
  Future<Map<String, dynamic>> authorize() => connect();
  @override
  Future<Map<String, dynamic>> send(Map<String, dynamic> command) => connect();
  @override
  Future<Map<String, dynamic>> refresh() => connect();
  @override
  void disconnect() {}
}
