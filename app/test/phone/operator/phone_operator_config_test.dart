import 'package:dsh_app/phone/operator/phone_operator_config.dart';
import 'package:dsh_app/phone/operator/phone_operator_model.dart';
import 'package:dsh_client/dsh_client.dart';
import 'package:flutter_test/flutter_test.dart';

const _selection = ModelSelection(provider: 'local-route', model: 'configured-model');
const _spec = ProviderModelSpec(
  id: 'configured-model',
  extra: {
    'reasoningEfforts': {'off': 'none', 'high': 'high'},
    'compat': {'maxTokensField': 'max_completion_tokens'},
  },
);
const _profile = ProviderProfile(
  route: 'local-route',
  api: 'openai-completions',
  baseUrl: 'https://gateway.example.invalid/v1',
  apiKeyEnv: 'LOCAL_MODEL_KEY',
  models: [_spec],
  headers: {'X-Tenant': 'account-a'},
);

ModelCatalog _catalog([ModelSelection selection = _selection]) => ModelCatalog(
  defaultSelection: selection,
  routableProviders: [selection.provider],
  failures: const [],
  groups: [
    ProviderGroup(selection.provider, selection.provider, [
      ModelInfo(provider: selection.provider, id: selection.model, name: selection.model),
    ]),
  ],
);

PhoneOperatorCredentialBinding _binding({
  String endpoint = 'https://gateway.example.invalid/v1',
  String ref = 'LOCAL_MODEL_KEY',
  String key = 'local-secret',
  Map<String, String> headers = const {'X-Tenant': 'account-a'},
}) => PhoneOperatorCredentialBinding.saved(
  api: ProviderApi.openaiCompletions,
  baseUrl: endpoint,
  keyRef: ref,
  key: key,
  headers: headers,
)!;

PhoneOperatorModel? _resolve(PhoneOperatorCredentialBinding? binding) => resolvePhoneOperatorModel(
  selection: _selection,
  catalog: _catalog(),
  officialKey: '',
  providers: const ProviderSettings(profiles: [_profile], revision: 1),
  providerKeys: const {'local-route': 'local-secret'},
  keyBinding: binding,
);

void main() {
  test('the official route requires its actual endpoint and key reference', () {
    expect(phoneOperatorUsesOfficialEndpoint({}, baseEnvironmentAbsent: true), isTrue);
    expect(phoneOperatorUsesOfficialEndpoint({}, baseEnvironmentAbsent: false), isFalse);
    expect(
      phoneOperatorUsesOfficialEndpoint({
        'baseURL': 'https://api.deepseek.com/anthropic/v1',
      }, baseEnvironmentAbsent: false),
      isTrue,
    );
    expect(
      phoneOperatorUsesOfficialEndpoint({'baseURL': 'https://other.example.invalid'}, baseEnvironmentAbsent: true),
      isFalse,
    );
    expect(phoneOperatorUsesOfficialEndpoint({'apiKeyEnv': 'OTHER_KEY'}, baseEnvironmentAbsent: true), isFalse);
    const official = ModelSelection(provider: 'deepseek-official', model: 'deepseek-flash');
    expect(resolvePhoneOperatorModel(selection: official, catalog: _catalog(official), officialKey: 'local'), isNull);
    final resolved = resolvePhoneOperatorModel(
      selection: official,
      catalog: _catalog(official),
      officialKey: 'local',
      officialRouteVerified: true,
    )!;
    expect(resolved.endpoint.toString(), 'https://api.deepseek.com/anthropic/v1/messages');
    expect(resolved.body('rules', 'screen')['thinking'], {'type': 'disabled'});
  });

  test('protocol suffixes retain configured gateway paths', () {
    expect(
      phoneOperatorEndpoint(ProviderApi.anthropicMessages, 'https://example.invalid/prefix')?.path,
      '/prefix/v1/messages',
    );
    expect(
      phoneOperatorEndpoint(ProviderApi.anthropicMessages, 'https://example.invalid/prefix/v1/')?.path,
      '/prefix/v1/messages',
    );
    expect(
      phoneOperatorEndpoint(ProviderApi.anthropicMessages, 'https://example.invalid/prefix/v1/messages')?.path,
      '/prefix/v1/messages',
    );
    expect(
      phoneOperatorEndpoint(ProviderApi.openaiCompletions, 'https://example.invalid/v1/')?.path,
      '/v1/chat/completions',
    );
    expect(phoneOperatorEndpoint(ProviderApi.openaiResponses, 'https://example.invalid/v1')?.path, '/v1/responses');
    expect(phoneOperatorEndpoint(ProviderApi.openaiResponses, 'file:///local'), isNull);
  });

  test('saved local credentials remain bound to destination, key reference and headers', () {
    expect(_resolve(null), isNull);
    expect(_resolve(_binding(endpoint: 'https://other.example.invalid/v1')), isNull);
    expect(_resolve(_binding(ref: 'OTHER_KEY')), isNull);
    expect(_resolve(_binding(key: 'old-key')), isNull);
    expect(_resolve(_binding(headers: {'X-Tenant': 'account-b'})), isNull);
    expect(_resolve(_binding(headers: {'x-tenant': 'account-a'})), isNotNull);
    final restored = PhoneOperatorCredentialBinding.fromJson(_binding().toJson());
    expect(_resolve(restored), isNotNull);
    expect(_binding().toJson().values, isNot(contains('local-secret')));
  });

  test('a configured off mapping and max token field reach the wire unchanged', () {
    final model = _resolve(_binding())!;
    expect(model.model, 'configured-model');
    expect(model.body('rules', 'screen')['reasoning_effort'], 'none');
    expect(model.body('rules', 'screen')['max_completion_tokens'], 800);
    expect(model.body('rules', 'screen'), isNot(contains('max_tokens')));
  });

  test('a configured keyless route works without using another route key', () {
    const profile = ProviderProfile(
      route: 'local-route',
      api: 'openai-responses',
      baseUrl: 'http://localhost:8080/v1',
      models: [_spec],
    );
    final model = resolvePhoneOperatorModel(
      selection: _selection,
      catalog: _catalog(),
      officialKey: 'unrelated-key',
      providers: const ProviderSettings(profiles: [profile], revision: 1),
    )!;
    expect(model.apiKey, isEmpty);
    expect(model.protocol, PhoneOperatorProtocol.responses);
  });

  test('missing configured model never falls back to a different provider', () {
    expect(
      resolvePhoneOperatorModel(
        selection: const ModelSelection(provider: 'local-route', model: 'removed'),
        catalog: _catalog(),
        officialKey: 'local',
        providers: const ProviderSettings(profiles: [_profile], revision: 1),
        providerKeys: const {'local-route': 'local-secret'},
        keyBinding: _binding(),
      ),
      isNull,
    );
  });

  test('configured nonstandard thinking formats send their actual disabled fields', () {
    const expected = <String, Map<String, Object?>>{
      'qwen': {'enable_thinking': false},
      'qwen-chat-template': {
        'chat_template_kwargs': {'enable_thinking': false, 'preserve_thinking': true},
      },
      'zai': {
        'thinking': {'type': 'disabled'},
      },
      'deepseek': {
        'thinking': {'type': 'disabled'},
      },
      'together': {
        'reasoning': {'enabled': false},
      },
      'openrouter': {
        'reasoning': {'effort': 'none'},
      },
      'string-thinking': {'thinking': 'none'},
    };
    for (final entry in expected.entries) {
      final model = resolvePhoneOperatorModel(
        selection: _selection,
        catalog: _catalog(),
        officialKey: '',
        providers: const ProviderSettings(profiles: [_profile], revision: 1),
        providerKeys: const {'local-route': 'local-secret'},
        keyBinding: _binding(),
        providerCompat: {'thinkingFormat': entry.key},
      )!;
      expect(model.thinkingOff, entry.value, reason: entry.key);
      expect(model.body('rules', 'screen'), containsPair(entry.value.keys.single, entry.value.values.single));
    }
    expect(
      resolvePhoneOperatorModel(
        selection: _selection,
        catalog: _catalog(),
        officialKey: '',
        providers: const ProviderSettings(profiles: [_profile], revision: 1),
        providerKeys: const {'local-route': 'local-secret'},
        keyBinding: _binding(),
        providerCompat: {'thinkingFormat': 'chat-template'},
      ),
      isNull,
    );
  });

  test('effective model limits and inherited image capability reach the request', () {
    const profile = ProviderProfile(
      route: 'local-route',
      api: 'openai-completions',
      baseUrl: 'http://localhost:8080/v1',
      defaultMaxTokens: 256,
      defaultInput: ['text', 'image'],
      models: [ProviderModelSpec(id: 'configured-model', maxTokens: 512, input: [])],
    );
    final model = resolvePhoneOperatorModel(
      selection: _selection,
      catalog: _catalog(),
      officialKey: '',
      providers: const ProviderSettings(profiles: [profile], revision: 1),
      providerCompat: {'maxTokensField': 'max_tokens'},
    )!;
    expect(model.body('rules', 'screen')['max_tokens'], 512);
    expect(model.body('rules', 'screen'), isNot(contains('max_completion_tokens')));
    expect(model.supportsImages, isTrue);
  });
}
