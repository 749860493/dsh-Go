import 'dart:async';
import 'dart:convert';

import 'package:dsh_app/phone/operator/phone_operator_bridge.dart';
import 'package:dsh_app/phone/operator/phone_operator_model.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

const channel = PhoneOperatorBridge.channel;
final model = PhoneOperatorModel(
  endpoint: Uri.parse('https://example.invalid/v1/chat/completions'),
  protocol: PhoneOperatorProtocol.completions,
  model: 'mobile',
  apiKey: '',
);

String page(String id, String label) => '屏幕 $id · Example · 竖屏 · 键盘收起 · 共 1 项\n中部\n  [1] 文本 $label';

Map<String, Object?> start(String id, {int budget = 10000}) => {
  'invocation': id,
  'sessionId': 'session-$id',
  'goal': '查看详情',
  'initialOutput': {'text': page('s1', '列表'), 'isError': false},
  'deadlineRemainingMs': budget,
};

Future<Object?> push(String method, Map<String, Object?> arguments) {
  final reply = Completer<Object?>();
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  unawaited(
    messenger.handlePlatformMessage(channel.name, channel.codec.encodeMethodCall(MethodCall(method, arguments)), (
      data,
    ) {
      try {
        reply.complete(data == null ? null : channel.codec.decodeEnvelope(data));
      } catch (error, stack) {
        reply.completeError(error, stack);
      }
    }),
  );
  return reply.future;
}

http.Response response(String records) {
  final event = jsonEncode({
    'choices': [
      {
        'delta': {'content': records},
        'finish_reason': 'stop',
      },
    ],
  });
  return http.Response.bytes(utf8.encode('data: $event\n\ndata: [DONE]\n\n'), 200);
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();
  final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
  late PhoneOperatorBridge bridge;
  final calls = <MethodCall>[];
  setUp(() {
    calls.clear();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'operatorStep') return {'text': page('s2', '详情'), 'isError': false};
      return true;
    });
  });
  tearDown(() {
    bridge.dispose();
    messenger.setMockMethodCallHandler(channel, null);
  });

  test('registers once, reuses the native initial screen and returns the evidence from a streamed action', () async {
    var requests = 0;
    bridge = PhoneOperatorBridge(
      loadModel: (session) async {
        expect(session, 'session-one');
        return model;
      },
      clientFactory: () => MockClient((request) async {
        requests++;
        final body = jsonDecode(request.body) as Map;
        expect(body['stream'], true);
        expect((body['messages'] as List).last['content'], contains('列表'));
        return response('{"do":"key","key":"back"}\n{"done":true,"evidence":["[1] 文本 详情"]}\n');
      }),
    )..attach();
    final result = await push('operatorStart', start('one')) as Map;
    expect(result['isError'], false);
    expect(result['text'], contains('证据：\n  [1] 文本 详情'));
    expect(requests, 1);
    expect(calls.map((c) => c.method), ['operatorReady', 'operatorStep']);
    expect(calls[1].arguments, containsPair('name', 'key'));
    expect(calls[1].arguments, containsPair('invocation', 'one'));
    bridge.dispose();
    await Future<void>.delayed(Duration.zero);
    expect(calls.last.arguments, {'ready': false});
  });

  test(
    'missing configuration returns the single-step fallback without requesting a model or performing actions',
    () async {
      bridge = PhoneOperatorBridge(loadModel: (_) async => null)..attach();
      final result = await push('operatorStart', start('no-key')) as Map;
      expect(result['isError'], true);
      expect(result['text'], contains('单步'));
      expect(calls.map((c) => c.method), ['operatorReady']);
    },
  );

  test('cancelling one invocation during model resolution leaves the other session usable', () async {
    final firstLookup = Completer<PhoneOperatorModel?>();
    final entered = Completer<void>();
    bridge = PhoneOperatorBridge(
      loadModel: (session) async {
        if (session == 'session-first') {
          entered.complete();
          return firstLookup.future;
        }
        return model;
      },
      clientFactory: () => MockClient((_) async => response('{"handoff":"需要用户补充目标"}\n')),
    )..attach();
    final first = push('operatorStart', start('first'));
    await entered.future;
    await push('operatorCancel', {'invocation': 'first'});
    expect((await first as Map)['text'], contains('中止'));
    firstLookup.complete(model);
    final second = await push('operatorStart', start('second')) as Map;
    expect(second['isError'], false);
    expect(second['text'], contains('需要用户补充目标'));
    expect(calls.where((c) => c.method == 'operatorAbort'), isEmpty);
    expect(calls.where((c) => c.method == 'operatorStep'), isEmpty);
  });

  test(
    'disposing while native is confirming aborts that invocation without dispatching its next buffered step',
    () async {
      final observing = Completer<void>();
      final receipt = Completer<Map<String, Object?>>();
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        if (call.method == 'operatorStep') {
          observing.complete();
          return receipt.future;
        }
        if (call.method == 'operatorAbort') receipt.complete({'text': 'stopped', 'isError': true});
        return true;
      });
      bridge = PhoneOperatorBridge(
        loadModel: (_) async => model,
        clientFactory: () =>
            MockClient((_) async => response('{"do":"key","key":"back"}\n{"do":"key","key":"home"}\n')),
      )..attach();
      final active = push('operatorStart', start('old'));
      await observing.future;
      bridge.dispose();
      final result = await active as Map;
      expect(result['isError'], false);
      expect(result['text'], contains('已停止'));
      expect(calls.where((c) => c.method == 'operatorStep'), hasLength(1));
      expect(calls.singleWhere((c) => c.method == 'operatorAbort').arguments, {'invocation': 'old'});
    },
  );

  test('an exhausted native budget starts neither key lookup nor a step', () async {
    bridge = PhoneOperatorBridge(loadModel: (_) => fail('budget expired before configuration'))..attach();
    final result = await push('operatorStart', start('expired', budget: 0)) as Map;
    expect(result['text'], contains('中止'));
    expect(calls.map((c) => c.method), ['operatorReady', 'operatorAbort']);
  });
}
