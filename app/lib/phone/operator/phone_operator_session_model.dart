import 'dart:async';

import 'package:dsh_client/dsh_client.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';

import '../../state/connection_state.dart';
import '../../state/phone_operator_settings.dart';
import '../../state/provider_keys.dart';
import '../../state/settings_state.dart';
import 'phone_operator_config.dart';
import 'phone_operator_credentials.dart';
import 'phone_operator_model.dart';

/// Native session IDs belong to the local engine, independently of which host
/// or chat is currently visible. Never activate a session to inspect its model.
Future<PhoneOperatorModel?> loadPhoneOperatorModel(Ref ref, String sessionId) async {
  final connection = ref.read(localConnectionProvider).value;
  if (connection == null) return null;
  final client = connection.client;
  final preference = ref.read(phoneOperatorModelPreferenceProvider.future);
  final officialKey = ref.read(settingsProvider).apiKey;
  final vault = ref.read(providerKeyVaultProvider);
  final (projections, catalog, preferred) = await (client.projections(sessionId), client.listModels(), preference).wait;
  if (projections == null) return null;
  final selection = preferred ?? projections.nextModel ?? catalog.defaultSelection;
  if (selection == null) return null;

  if (selection.provider == 'deepseek-official') {
    final section = await client.settingsSection('llm-deepseek');
    if (section == null) return null;
    var baseEnvironmentAbsent = false;
    if (section.value['baseURL'] == null) {
      final status = await client.describeCredentials(['DEEPSEEK_BASE_URL']);
      baseEnvironmentAbsent = status['DEEPSEEK_BASE_URL']?.configured == false;
    }
    // The API exposes credential metadata, never its value. This request uses
    // the person's local App key, not a key copied back from the engine.
    return resolvePhoneOperatorModel(
      selection: selection,
      catalog: catalog,
      officialKey: officialKey,
      officialRouteVerified: phoneOperatorUsesOfficialEndpoint(
        section.value,
        baseEnvironmentAbsent: baseEnvironmentAbsent,
      ),
    );
  }
  final section = await client.settingsSection(piAiSettingsNs);
  if (section == null) return null;
  final providers = ProviderSettings.fromSection(section);
  final profile = providers.byRoute(selection.provider);
  if (profile == null || !profile.handDeclared || (profile.apiKeyEnv?.trim().isEmpty ?? true)) return null;
  final (keys, binding) = await (vault.readAll(), const PhoneOperatorCredentialStore().read(selection.provider)).wait;
  return resolvePhoneOperatorModel(
    selection: selection,
    catalog: catalog,
    officialKey: '',
    providers: providers,
    providerKeys: keys,
    keyBinding: binding,
    providerCompat: _providerCompat(section, selection.provider),
  );
}

/// Lists models the phone can call directly using this device's configuration.
Future<List<ModelInfo>> listPhoneOperatorModels(Ref ref) async {
  final connection = ref.watch(localConnectionProvider.future);
  final officialKey = ref.watch(settingsProvider.select((settings) => settings.apiKey));
  final vault = ref.watch(providerKeyVaultProvider);
  final local = await connection;
  if (local == null || !local.isLocal) return const [];
  final client = local.client;
  final (catalog, settings) = await (client.listModels(), client.describeSettings()).wait;
  final official = settings.namespaces['llm-deepseek']?.value;
  final custom = settings.namespaces[piAiSettingsNs]?.section;
  final providers = custom == null ? null : ProviderSettings.fromSection(custom);
  final routes = catalog.models.map((model) => model.provider).toSet();

  Future<bool> verifyOfficial() async {
    if (official == null || officialKey.trim().isEmpty || !routes.contains('deepseek-official')) return false;
    var baseEnvironmentAbsent = false;
    if (official['baseURL'] == null) {
      final status = await client.describeCredentials(['DEEPSEEK_BASE_URL']);
      baseEnvironmentAbsent = status['DEEPSEEK_BASE_URL']?.configured == false;
    }
    return phoneOperatorUsesOfficialEndpoint(official, baseEnvironmentAbsent: baseEnvironmentAbsent);
  }

  final keyedRoutes = (providers?.profiles ?? const <ProviderProfile>[]).where(
    (profile) =>
        routes.contains(profile.route) && profile.handDeclared && (profile.apiKeyEnv?.trim().isNotEmpty ?? false),
  );
  final (verified, keys, bindings) = await (
    verifyOfficial(),
    keyedRoutes.isEmpty ? Future.value(const <String, String>{}) : vault.readAll(),
    Future.wait(
      keyedRoutes.map(
        (profile) async => MapEntry(profile.route, await const PhoneOperatorCredentialStore().read(profile.route)),
      ),
    ),
  ).wait;
  final byRoute = Map.fromEntries(bindings);
  return [
    for (final model in catalog.models)
      if (resolvePhoneOperatorModel(
            selection: ModelSelection(provider: model.provider, model: model.id),
            catalog: catalog,
            officialKey: officialKey,
            officialRouteVerified: verified,
            providers: providers,
            providerKeys: keys,
            keyBinding: byRoute[model.provider],
            providerCompat: _providerCompat(custom, model.provider),
          ) !=
          null)
        model,
  ];
}

Map<String, Object?> _providerCompat(SettingsSection? section, String route) {
  final routes = section?.value['providers'];
  final profile = routes is Map ? routes[route] : null;
  final compat = profile is Map ? profile['compat'] : null;
  return compat is Map<String, Object?> ? compat : const {};
}
