import 'package:material_ui/material_ui.dart';

/// Updates use reserved space so messages never move the plots or scroll position.
class TelemetryStatus extends StatelessWidget {
  const TelemetryStatus({
    super.key,
    required this.transport,
    required this.busy,
    this.notice,
    this.error,
    required this.retry,
  });
  final String transport;
  final bool busy;
  final String? notice, error;
  final VoidCallback retry;
  @override
  Widget build(BuildContext context) {
    final message = error ?? notice ?? '';
    final style = Theme.of(context).textTheme.bodyMedium!;
    final line =
        MediaQuery.textScalerOf(context).scale(style.fontSize ?? 14) *
        (style.height ?? 1.5);
    return Column(
      children: [
        SizedBox(
          height: (line * 2 + 12).clamp(56, double.infinity).toDouble(),
          child: Row(
            children: [
              Expanded(
                child: Column(
                  mainAxisAlignment: MainAxisAlignment.center,
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    Text(
                      'Transport: $transport',
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                    ),
                    Text(
                      message,
                      maxLines: 1,
                      overflow: TextOverflow.ellipsis,
                      style: error == null
                          ? style
                          : style.copyWith(
                              color: Theme.of(context).colorScheme.error,
                            ),
                    ),
                  ],
                ),
              ),
              SizedBox(
                width: 48,
                child: message.isEmpty
                    ? null
                    : IconButton(
                        tooltip: 'Update details',
                        icon: Icon(
                          error == null
                              ? Icons.info_outline
                              : Icons.error_outline,
                        ),
                        onPressed: () => showDialog<void>(
                          context: context,
                          builder: (context) => AlertDialog(
                            title: Text(
                              error == null
                                  ? 'View update'
                                  : 'Unable to update',
                            ),
                            content: SelectableText(message),
                            actions: [
                              TextButton(
                                onPressed: () => Navigator.pop(context),
                                child: const Text('Close'),
                              ),
                            ],
                          ),
                        ),
                      ),
              ),
              SizedBox(
                width: 48,
                child: error == null
                    ? null
                    : IconButton(
                        tooltip: 'Retry update',
                        icon: const Icon(Icons.refresh),
                        onPressed: retry,
                      ),
              ),
            ],
          ),
        ),
        SizedBox(
          height: 4,
          child: busy ? const LinearProgressIndicator() : null,
        ),
      ],
    );
  }
}
