import 'package:material_ui/material_ui.dart';

import 'accounts.dart';

Future<bool> confirm(
  BuildContext context,
  String title,
  String message,
) async =>
    await showDialog<bool>(
      context: context,
      builder: (context) => AlertDialog(
        title: Text(title),
        content: Text(message),
        actions: [
          TextButton(
            onPressed: () => Navigator.pop(context, false),
            child: const Text('Cancel'),
          ),
          FilledButton(
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Confirm'),
          ),
        ],
      ),
    ) ??
    false;

class InputDialog extends StatefulWidget {
  const InputDialog({
    super.key,
    required this.title,
    required this.label,
    required this.save,
    this.initial = '',
    this.maxLength = 100,
    this.description,
    this.allowEmpty = false,
  });
  final String title, label, initial;
  final String? description;
  final int maxLength;
  final bool allowEmpty;
  final Future<void> Function(String) save;
  @override
  State<InputDialog> createState() => _InputDialogState();
}

class _InputDialogState extends State<InputDialog> {
  late final text = TextEditingController(text: widget.initial);
  bool busy = false;
  String? error;
  @override
  void dispose() {
    text.dispose();
    super.dispose();
  }

  Future<void> save() async {
    if (!widget.allowEmpty && text.text.trim().isEmpty) {
      setState(() => error = 'Enter a value.');
      return;
    }
    setState(() {
      busy = true;
      error = null;
    });
    try {
      await widget.save(text.text.trim());
      if (mounted) Navigator.pop(context);
    } catch (failure) {
      if (mounted) setState(() => error = accountError(failure));
    } finally {
      if (mounted) setState(() => busy = false);
    }
  }

  @override
  Widget build(BuildContext context) => PopScope(
    canPop: !busy,
    child: AlertDialog(
      title: Text(widget.title),
      content: SizedBox(
        width: 400,
        child: Column(
          mainAxisSize: MainAxisSize.min,
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            if (widget.description != null) ...[
              Text(widget.description!),
              const SizedBox(height: 16),
            ],
            TextField(
              controller: text,
              autofocus: true,
              maxLength: widget.maxLength,
              decoration: InputDecoration(labelText: widget.label),
              onSubmitted: (_) {
                if (!busy) save();
              },
            ),
            if (error != null)
              Text(
                error!,
                style: TextStyle(color: Theme.of(context).colorScheme.error),
              ),
          ],
        ),
      ),
      actions: [
        TextButton(
          onPressed: busy ? null : () => Navigator.pop(context),
          child: const Text('Cancel'),
        ),
        FilledButton(
          onPressed: busy ? null : save,
          child: Text(busy ? 'Saving…' : 'Save'),
        ),
      ],
    ),
  );
}

class ErrorNotice extends StatelessWidget {
  const ErrorNotice(this.message, {super.key, this.retry});
  final String message;
  final VoidCallback? retry;
  @override
  Widget build(BuildContext context) => Card(
    color: Theme.of(context).colorScheme.errorContainer,
    child: Padding(
      padding: const EdgeInsets.all(16),
      child: Row(
        children: [
          Expanded(child: Text(message)),
          if (retry != null)
            TextButton(onPressed: retry, child: const Text('Retry')),
        ],
      ),
    ),
  );
}
