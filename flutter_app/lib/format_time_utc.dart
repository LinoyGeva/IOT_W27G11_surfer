String formatTime(String timestamp, String timezone) =>
    '${DateTime.parse(timestamp).toUtc().toIso8601String()} (UTC)';
