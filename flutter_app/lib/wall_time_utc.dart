DateTime wallTime(DateTime utc, String timezone) {
  if (timezone != 'UTC' && timezone != 'Etc/UTC') {
    throw const FormatException('Use an explicit UTC offset on this platform.');
  }
  return utc.toUtc();
}
