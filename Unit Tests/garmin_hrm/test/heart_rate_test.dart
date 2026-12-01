// Synthetic Heart Rate Measurement packets; no Bluetooth hardware is involved.

import 'package:flutter_test/flutter_test.dart';

import 'package:garmin_hrm_test/heart_rate.dart';

void main() {
  test('decodes 8-bit BPM without optional fields', () {
    final reading = decodeHeartRate([0x00, 72]);

    expect(reading.bpm, 72);
    expect(reading.contactDetected, isNull);
    expect(reading.energyExpendedKj, isNull);
    expect(reading.rrIntervalsMs, isEmpty);
  });

  test('decodes 16-bit little-endian BPM', () {
    expect(decodeHeartRate([0x01, 0x2C, 0x01]).bpm, 300);
  });

  test('reports contact only when the sensor supports it', () {
    expect(decodeHeartRate([0x06, 60]).contactDetected, isTrue);
    expect(decodeHeartRate([0x04, 60]).contactDetected, isFalse);
    expect(decodeHeartRate([0x02, 60]).contactDetected, isNull);
  });

  test('decodes energy and RR intervals in milliseconds', () {
    // flags: energy (0x08) + RR (0x10); energy 258 kJ; RR 1024 and 512.
    final reading =
        decodeHeartRate([0x18, 65, 0x02, 0x01, 0x00, 0x04, 0x00, 0x02]);

    expect(reading.energyExpendedKj, 258);
    expect(reading.rrIntervalsMs, [1000.0, 500.0]);
  });

  test('formats a reading as one status line', () {
    final reading = decodeHeartRate([0x16, 72, 0x00, 0x04]);

    expect('$reading', '72 BPM | contact: yes | RR: 1000 ms');
  });

  test('rejects malformed packets', () {
    expect(() => decodeHeartRate([]), throwsFormatException);
    expect(() => decodeHeartRate([0x01, 72]), throwsFormatException);
    expect(() => decodeHeartRate([0x10, 72]), throwsFormatException);
    expect(() => decodeHeartRate([0x10, 72, 0x00]), throwsFormatException);
    expect(() => decodeHeartRate([0x00, 72, 0x00]), throwsFormatException);
  });
}
