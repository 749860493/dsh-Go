import 'dart:convert';

import 'package:dsh_client/dsh_client.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:shared_preferences/shared_preferences.dart';

/// Null follows the caller's conversation. Only route/model names are stored;
/// requests always resolve their credentials from the existing key stores.
final phoneOperatorModelPreferenceProvider = AsyncNotifierProvider<PhoneOperatorModelPreference, ModelSelection?>(
  PhoneOperatorModelPreference.new,
);

class PhoneOperatorModelPreference extends AsyncNotifier<ModelSelection?> {
  static const _key = 'phone_operator_model';

  @override
  Future<ModelSelection?> build() async {
    final stored = (await SharedPreferences.getInstance()).getString(_key);
    if (stored == null) return null;
    try {
      return ModelSelection.fromJson(jsonDecode(stored));
    } on FormatException {
      return null;
    }
  }

  Future<void> select(ModelSelection? model) async {
    final previous = await future;
    // The fast path never changes the main conversation's thinking preference.
    final next = model == null ? null : ModelSelection(provider: model.provider, model: model.model);
    // Shown at once, so a second pick made while this one is saving compares against it.
    if (ref.mounted) state = AsyncData(next);
    final prefs = await SharedPreferences.getInstance();
    final saved = next == null ? await prefs.remove(_key) : await prefs.setString(_key, jsonEncode(next.toJson()));
    if (saved) return;
    if (ref.mounted) state = AsyncData(previous);
    throw StateError('phone operator preference was not saved');
  }
}
