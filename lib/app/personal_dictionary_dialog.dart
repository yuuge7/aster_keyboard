import 'package:flutter/material.dart';

import '../services/keyboard_settings.dart';

class PersonalDictionaryDialog extends StatefulWidget {
  const PersonalDictionaryDialog({
    super.key,
    required this.settings,
    required this.onSave,
  });
  final KeyboardSettings settings;

  /// Completes with whether Android saved the words; the dialog closes only then.
  final Future<bool> Function(Map<String, Object?>) onSave;
  @override
  State<PersonalDictionaryDialog> createState() =>
      _PersonalDictionaryDialogState();
}

class _PersonalDictionaryDialogState extends State<PersonalDictionaryDialog> {
  late final english = TextEditingController(
    text: widget.settings.text('personalWordsEn'),
  );
  late final romanian = TextEditingController(
    text: widget.settings.text('personalWordsRo'),
  );
  late String language = widget.settings.language;
  String? error;
  bool saving = false;
  static final _word = RegExp(r"^[\p{L}'’-]+$", unicode: true);
  @override
  void dispose() {
    english.dispose();
    romanian.dispose();
    super.dispose();
  }

  /// Names the first invalid list or word and shows its language, or returns null.
  String? problem() {
    for (final (code, name, controller) in [
      ('en', 'English', english),
      ('ro', 'Română', romanian),
    ]) {
      final words = controller.text
          .split('\n')
          .map((word) => word.trim())
          .where((word) => word.isNotEmpty)
          .toSet();
      if (words.length > 500) {
        language = code;
        return '$name has ${words.length} words. Use up to 500 words per language.';
      }
      for (final word in words) {
        if (word.length > 40 || !_word.hasMatch(word)) {
          language = code;
          return '$name: “$word” cannot be added. Use one word per line, up to 40 characters. Only letters, apostrophes, and hyphens are allowed.';
        }
      }
    }
    return null;
  }

  Future<void> save() async {
    final issue = problem();
    if (issue != null) {
      setState(() => error = issue);
      return;
    }
    setState(() {
      saving = true;
      error = null;
    });
    final saved = await widget.onSave({
      'personalWordsEn': english.text,
      'personalWordsRo': romanian.text,
    });
    if (!mounted) return;
    if (saved) {
      Navigator.pop(context);
      return;
    }
    // Keep the typed words so nothing is lost when Android rejects them.
    setState(() {
      saving = false;
      error = 'These words were not saved. Check them and try again.';
    });
  }

  @override
  Widget build(BuildContext context) => AlertDialog(
    title: const Text('Personal dictionary'),
    content: SizedBox(
      width: 360,
      child: SingleChildScrollView(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            SegmentedButton<String>(
              segments: const [
                ButtonSegment(value: 'en', label: Text('English')),
                ButtonSegment(value: 'ro', label: Text('Română')),
              ],
              selected: {language},
              onSelectionChanged: (values) =>
                  setState(() => language = values.first),
            ),
            const SizedBox(height: 18),
            TextField(
              key: ValueKey('dictionary-$language'),
              controller: language == 'en' ? english : romanian,
              minLines: 5,
              maxLines: 8,
              autocorrect: false,
              enableSuggestions: false,
              keyboardType: TextInputType.multiline,
              decoration: const InputDecoration(
                labelText: 'One word per line',
                alignLabelWithHint: true,
                helperText: 'Up to 500 words for each language.',
              ),
            ),
            if (error != null)
              Padding(
                padding: const EdgeInsets.only(top: 12),
                child: Text(
                  error!,
                  style: TextStyle(color: Theme.of(context).colorScheme.error),
                ),
              ),
          ],
        ),
      ),
    ),
    actions: [
      TextButton(
        onPressed: saving ? null : () => Navigator.pop(context),
        child: const Text('Cancel'),
      ),
      FilledButton(
        onPressed: saving ? null : save,
        child: const Text('Save words'),
      ),
    ],
  );
}
