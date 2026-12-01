import 'dart:convert';
import 'dart:math' as math;

import 'package:crypto/crypto.dart';
import 'package:dsh_client/dsh_client.dart';

import 'phone_operator_model.dart';

/// Resolves only the calling local engine's selected route. A key held solely
/// by a host or subscription is unavailable to the direct phone request.
PhoneOperatorModel? resolvePhoneOperatorModel({
  required ModelSelection selection,
  required ModelCatalog catalog,
  required String officialKey,
  bool officialRouteVerified = false,
  ProviderSettings? providers,
  Map<String, String> providerKeys = const {},
  PhoneOperatorCredentialBinding? keyBinding,
  Map<String, Object?> providerCompat = const {},
}) {
  if (!catalog.models.any((model) => model.provider == selection.provider && model.id == selection.model)) return null;
  if (selection.provider == 'deepseek-official') {
    if (!officialRouteVerified || officialKey.trim().isEmpty) return null;
    return PhoneOperatorModel(
      endpoint: Uri.parse('https://api.deepseek.com/anthropic/v1/messages'),
      protocol: PhoneOperatorProtocol.messages,
      model: selection.model,
      apiKey: officialKey.trim(),
      supportsImages: selection.model == 'deepseek-flash',
    );
  }
  final profile = providers?.byRoute(selection.provider);
  if (profile == null || !profile.handDeclared || (profile.apiKeyEnv?.trim().isEmpty ?? true)) return null;
  final declared = profile.models.where((model) => model.id == selection.model).firstOrNull;
  if (declared == null) return null;
  final endpoint = phoneOperatorEndpoint(profile.protocol!, profile.baseUrl!);
  if (endpoint == null) return null;
  final key = providerKeys[profile.route];
  if (key == null || key.trim().isEmpty || keyBinding?.matches(profile, key) != true) return null;
  final protocol = switch (profile.protocol!) {
    ProviderApi.anthropicMessages => PhoneOperatorProtocol.messages,
    ProviderApi.openaiCompletions => PhoneOperatorProtocol.completions,
    ProviderApi.openaiResponses => PhoneOperatorProtocol.responses,
  };
  final modelCompat = declared.extra['compat'];
  final compat = {
    ..._knownCompatibility(endpoint),
    ...providerCompat,
    if (modelCompat is Map<String, Object?>) ...modelCompat,
  };
  final off = _thinkingOff(profile.protocol!, declared, compat);
  if (off == null) return null;
  final maxTokensField = compat['maxTokensField'];
  final limit = math.min(800, declared.maxTokens ?? profile.defaultMaxTokens ?? 800);
  if (limit <= 0) return null;
  final openRouterRouting = compat['openRouterRouting'];
  final gateway = compat['vercelGatewayRouting'];
  final completionsOptions = <String, Object?>{
    if (openRouterRouting is Map<String, Object?>) 'provider': openRouterRouting,
    if (gateway is Map && (gateway['only'] != null || gateway['order'] != null))
      'providerOptions': {
        'gateway': {'only': ?gateway['only'], 'order': ?gateway['order']},
      },
  };
  return PhoneOperatorModel(
    endpoint: endpoint,
    protocol: protocol,
    model: selection.model,
    apiKey: key,
    headers: profile.headers,
    thinkingOff: off,
    maxTokensField: maxTokensField == 'max_tokens' ? 'max_tokens' : 'max_completion_tokens',
    maxOutputTokens: limit,
    supportsStore: compat['supportsStore'] != false,
    supportsUsageInStreaming: compat['supportsUsageInStreaming'] != false,
    requiresFinishReason: compat['supportsFinishReason'] != false,
    completionsOptions: completionsOptions,
    supportsImages: declared.acceptsImages(routeDefault: profile.defaultInput ?? const ['text']),
  );
}

// Match known endpoint defaults of the locked pi-ai adapter; explicit route
// and model compatibility settings always take precedence.
Map<String, Object?> _knownCompatibility(Uri endpoint) {
  final host = endpoint.host.toLowerCase();
  return switch (host) {
    'api.deepseek.com' => {'thinkingFormat': 'deepseek', 'maxTokensField': 'max_tokens', 'supportsStore': false},
    'api.z.ai' || 'open.bigmodel.cn' => {
      'thinkingFormat': 'zai',
      'maxTokensField': 'max_tokens',
      'supportsReasoningEffort': false,
      'supportsStore': false,
    },
    'api.together.ai' || 'api.together.xyz' => {
      'thinkingFormat': 'together',
      'maxTokensField': 'max_tokens',
      'supportsReasoningEffort': false,
      'supportsStore': false,
    },
    'openrouter.ai' => {'thinkingFormat': 'openrouter'},
    'api.moonshot.ai' || 'api.moonshot.cn' || 'integrate.api.nvidia.com' || 'gateway.ai.cloudflare.com' => {
      'maxTokensField': 'max_tokens',
      'supportsReasoningEffort': false,
      'supportsStore': false,
    },
    'api.ant-ling.com' => {'thinkingFormat': 'ant-ling', 'maxTokensField': 'max_tokens', 'supportsStore': false},
    'chutes.ai' || 'api.chutes.ai' => {'maxTokensField': 'max_tokens', 'supportsStore': false},
    'api.x.ai' => {'supportsReasoningEffort': false, 'supportsStore': false},
    'api.cloudflare.com' || 'api.cerebras.ai' => {'supportsStore': false},
    'generativelanguage.googleapis.com'
        when endpoint.scheme == 'https' && endpoint.port == 443 && endpoint.path == '/v1beta/openai/chat/completions' =>
      {'supportsStore': false},
    'api.mistral.ai'
        when endpoint.scheme == 'https' && endpoint.port == 443 && endpoint.path == '/v1/chat/completions' =>
      {'supportsStore': false},
    _ => const {},
  };
}

Map<String, Object?>? _thinkingOff(ProviderApi api, ProviderModelSpec model, Map<String, Object?> compat) {
  if (api == ProviderApi.anthropicMessages || !model.thinks) return const {};
  final efforts = model.reasoningEfforts!;
  final off = efforts['off'];
  if (api == ProviderApi.openaiResponses) {
    return efforts.containsKey('off')
        ? {
            if (off != null) 'reasoning': {'effort': off},
          }
        : null;
  }
  // These are the configured wire formats of the locked pi-ai adapter. More
  // complex chat-template mappings remain unavailable instead of enabling thought.
  return switch (compat['thinkingFormat'] ?? 'openai') {
    'qwen' => {'enable_thinking': false},
    'qwen-chat-template' => {
      'chat_template_kwargs': {'enable_thinking': false, 'preserve_thinking': true},
    },
    'zai' => {
      'thinking': {'type': 'disabled'},
    },
    'deepseek' => {
      if (!efforts.containsKey('off') || off != null) 'thinking': {'type': 'disabled'},
    },
    'together' => {
      'reasoning': {'enabled': false},
    },
    'openrouter' => {
      if (!efforts.containsKey('off') || off != null) 'reasoning': {'effort': off ?? 'none'},
    },
    'string-thinking' => {if (!efforts.containsKey('off') || off != null) 'thinking': off ?? 'none'},
    'openai' when efforts.containsKey('off') && (off == null || compat['supportsReasoningEffort'] != false) => {
      'reasoning_effort': ?off,
    },
    _ => null,
  };
}

/// An official route name can still point at a configured gateway. A missing
/// baseURL also inherits DEEPSEEK_BASE_URL, so its absence must be read back.
bool phoneOperatorUsesOfficialEndpoint(Map<String, Object?> settings, {required bool baseEnvironmentAbsent}) {
  final keyRef = settings['apiKeyEnv'];
  if (keyRef != null && keyRef != 'DEEPSEEK_API_KEY') return false;
  final base = settings['baseURL'];
  if (base == null) return baseEnvironmentAbsent;
  return base is String &&
      const {
        'https://api.deepseek.com/anthropic',
        'https://api.deepseek.com/anthropic/',
        'https://api.deepseek.com/anthropic/v1',
        'https://api.deepseek.com/anthropic/v1/',
      }.contains(base);
}

Uri? phoneOperatorEndpoint(ProviderApi api, String baseUrl) {
  final base = Uri.tryParse(baseUrl);
  if (base == null || !const {'http', 'https'}.contains(base.scheme) || base.host.isEmpty) return null;
  final suffix = switch (api) {
    ProviderApi.anthropicMessages => '/v1/messages',
    ProviderApi.openaiCompletions => '/chat/completions',
    ProviderApi.openaiResponses => '/responses',
  };
  var path = base.path.replaceFirst(RegExp(r'/+$'), '');
  if (!path.endsWith(suffix)) {
    path += api == ProviderApi.anthropicMessages && path.endsWith('/v1') ? '/messages' : suffix;
  }
  return base.replace(path: path);
}

/// The old key vault is route-only. Record the destination when a key is
/// actually saved on this phone, so a later host edit cannot redirect it.
final class PhoneOperatorCredentialBinding {
  const PhoneOperatorCredentialBinding(this.endpoint, this.api, this.keyRef, this.digest, this.headersDigest);
  final String endpoint;
  final String api;
  final String keyRef;
  final String digest;
  final String headersDigest;

  static PhoneOperatorCredentialBinding? fromJson(Object? json) {
    if (json is! Map || !['endpoint', 'api', 'keyRef', 'digest', 'headersDigest'].every((key) => json[key] is String)) {
      return null;
    }
    return PhoneOperatorCredentialBinding(
      json['endpoint'] as String,
      json['api'] as String,
      json['keyRef'] as String,
      json['digest'] as String,
      json['headersDigest'] as String,
    );
  }

  static PhoneOperatorCredentialBinding? saved({
    required ProviderApi api,
    required String baseUrl,
    required String keyRef,
    required String key,
    Map<String, String> headers = const {},
  }) {
    final endpoint = phoneOperatorEndpoint(api, baseUrl);
    if (endpoint == null) return null;
    return PhoneOperatorCredentialBinding(
      endpoint.toString(),
      api.wire,
      keyRef,
      sha256.convert(utf8.encode(key)).toString(),
      _headersDigest(headers),
    );
  }

  bool matches(ProviderProfile profile, String key) =>
      profile.protocol != null &&
      endpoint == phoneOperatorEndpoint(profile.protocol!, profile.baseUrl ?? '')?.toString() &&
      api == profile.api &&
      keyRef == profile.apiKeyEnv &&
      headersDigest == _headersDigest(profile.headers) &&
      digest == sha256.convert(utf8.encode(key)).toString();

  static String _headersDigest(Map<String, String> headers) {
    final normalized = {for (final entry in headers.entries) entry.key.toLowerCase(): entry.value};
    final keys = normalized.keys.toList()..sort();
    return sha256.convert(utf8.encode(jsonEncode({for (final key in keys) key: normalized[key]}))).toString();
  }

  Map<String, String> toJson() => {
    'endpoint': endpoint,
    'api': api,
    'keyRef': keyRef,
    'digest': digest,
    'headersDigest': headersDigest,
  };
}
