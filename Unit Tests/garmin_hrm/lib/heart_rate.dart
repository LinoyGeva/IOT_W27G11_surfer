import 'dart:async';

import 'package:flutter_blue_plus/flutter_blue_plus.dart';

/// Bluetooth SIG Heart Rate Service, advertised by the Garmin HRM band.
final Guid heartRateService = Guid('180D');

/// Heart Rate Measurement characteristic (notify-only).
final Guid heartRateMeasurement = Guid('2A37');

/// One decoded Heart Rate Measurement notification.
class HeartRateReading {
  const HeartRateReading({
    required this.bpm,
    this.contactDetected,
    this.energyExpendedKj,
    this.rrIntervalsMs = const [],
  });

  final int bpm;

  /// Null when the band does not report skin contact.
  final bool? contactDetected;

  final int? energyExpendedKj;

  /// Beat-to-beat intervals, converted from 1/1024 s units to milliseconds.
  final List<double> rrIntervalsMs;

  @override
  String toString() {
    final parts = ['$bpm BPM'];
    if (contactDetected != null) {
      parts.add('contact: ${contactDetected! ? 'yes' : 'no'}');
    }
    if (energyExpendedKj != null) parts.add('energy: $energyExpendedKj kJ');
    if (rrIntervalsMs.isNotEmpty) {
      final rr = rrIntervalsMs.map((ms) => ms.toStringAsFixed(0)).join(', ');
      parts.add('RR: $rr ms');
    }
    return parts.join(' | ');
  }
}

/// Decodes a Heart Rate Measurement (0x2A37) value.
///
/// Throws [FormatException] for empty, truncated or over-long packets.
HeartRateReading decodeHeartRate(List<int> data) {
  if (data.isEmpty) throw const FormatException('Missing flags');
  final flags = data[0];
  var offset = 1;

  int takeUint(int size) {
    if (offset + size > data.length) {
      throw FormatException('Truncated measurement', data, offset);
    }
    var value = 0;
    for (var i = 0; i < size; i++) {
      value |= data[offset + i] << (8 * i); // little-endian
    }
    offset += size;
    return value;
  }

  final bpm = takeUint(flags & 0x01 != 0 ? 2 : 1);
  final contact = flags & 0x04 != 0 ? flags & 0x02 != 0 : null;
  final energy = flags & 0x08 != 0 ? takeUint(2) : null;

  final rr = <double>[];
  if (flags & 0x10 != 0) {
    if (offset >= data.length) {
      throw const FormatException('RR flag set without intervals');
    }
    while (offset < data.length) {
      rr.add(takeUint(2) * 1000 / 1024);
    }
  }
  if (offset != data.length) {
    throw FormatException('Unexpected trailing bytes', data, offset);
  }

  return HeartRateReading(
    bpm: bpm,
    contactDetected: contact,
    energyExpendedKj: energy,
    rrIntervalsMs: rr,
  );
}

/// Enables Heart Rate Measurement notifications on a connected [device] and
/// calls [onReading] for each decoded packet.
///
/// Packets that fail to decode are passed to [onError] as [FormatException]s.
/// The subscription is cancelled automatically when the device disconnects.
Future<StreamSubscription<HeartRateReading>> listenToHeartRate(
  BluetoothDevice device, {
  required void Function(HeartRateReading reading) onReading,
  required void Function(Object error) onError,
}) async {
  final services = await device.discoverServices();
  final service = services.firstWhere(
    (s) => s.uuid == heartRateService,
    orElse: () => throw StateError('Heart Rate Service not found on device.'),
  );
  final characteristic = service.characteristics.firstWhere(
    (c) => c.uuid == heartRateMeasurement,
    orElse: () => throw StateError('Heart Rate Measurement not found.'),
  );

  // Listen before enabling notifications so the first packet is not missed.
  final subscription = characteristic.onValueReceived
      .map(decodeHeartRate)
      .listen(onReading, onError: onError);
  device.cancelWhenDisconnected(subscription);
  await characteristic.setNotifyValue(true);
  return subscription;
}
