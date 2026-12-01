import 'dart:async';
import 'dart:convert';

import 'package:dsh_client/dsh_client.dart' show ProviderApi;
import 'package:dsh_app/phone/operator/phone_operator_bridge.dart';
import 'package:dsh_app/phone/operator/phone_operator_model.dart';
import 'package:dsh_app/phone/operator/phone_operator_receipts.dart';
import 'package:dsh_app/phone/operator/phone_operator_request_log.dart';
import 'package:flutter/services.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

const channel = PhoneOperatorBridge.channel;
const traceProcess = 'ac079df0-aab0-4a9b-95f7-85628e82d333';
final model = PhoneOperatorModel(
  endpoint: Uri.parse('https://example.invalid/v1/chat/completions'),
  protocol: ProviderApi.openaiCompletions,
  model: 'mobile',
  apiKey: '',
);

String page(String id, String label) => '屏幕 $id · Example · 竖屏 · 键盘收起 · 共 1 项\n中部\n  [1] 文本 $label';

Map<String, Object?> start(String id, {int budget = 10000}) => {
  'invocation': id,
  'sessionId': 'session-$id',
  'taskId': 73,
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

http.Response response(String records, {Map<String, Object?>? usage}) {
  final event = jsonEncode({
    'usage': ?usage,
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
  late PhoneOperatorRequestLog log;
  final calls = <MethodCall>[];
  setUp(() {
    calls.clear();
    log = PhoneOperatorRequestLog();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'operatorStep') return {'text': page('s2', '详情'), 'isError': false};
      return true;
    });
  });
  tearDown(() {
    bridge.dispose();
    log.dispose();
    messenger.setMockMethodCallHandler(channel, null);
  });

  test('registers once, reuses the native initial screen and returns the evidence from a streamed action', () async {
    var requests = 0;
    bridge = PhoneOperatorBridge(
      requestLog: log,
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
      bridge = PhoneOperatorBridge(requestLog: log, loadModel: (_) async => null)..attach();
      final result = await push('operatorStart', start('no-key')) as Map;
      expect(result['isError'], true);
      expect(result['text'], '快档没有可用的模型，请用单步工具');
      expect(log.take(73), isEmpty);
      expect(calls.map((c) => c.method), ['operatorReady']);
    },
  );

  test('each physical model request is associated with the native task, including zero and absent usage', () async {
    var count = 0;
    bridge = PhoneOperatorBridge(
      requestLog: log,
      loadModel: (_) async => model,
      clientFactory: () => MockClient((_) async {
        if (++count == 1) {
          return response(
            '{"do":"key","key":"back"}\n',
            usage: {
              'prompt_tokens': 0,
              'completion_tokens': 0,
              'prompt_tokens_details': {'cached_tokens': 0},
            },
          );
        }
        return response('{"done":true,"evidence":["[1] 文本 详情"]}\n');
      }),
    )..attach();
    final published = log.events.take(2).toList();
    final end = await push('operatorStart', {...start('mixed'), 'taskId': 9821, 'traceProcessId': traceProcess}) as Map;
    expect(end['isError'], false);
    expect(count, 2);
    final saved = log.peek(9821, traceProcessId: traceProcess);
    expect(log.peek(9821, traceProcessId: traceProcess), saved);
    expect(log.peek(9821, traceProcessId: 'other-native-process'), isEmpty);
    expect(saved, await published);
    expect(saved.map((r) => r.requestId), ['mixed/1', 'mixed/2']);
    expect(saved.every((r) => r.nativeTaskId == 9821 && r.outcome == PhoneOperatorRequestOutcome.success), true);
    expect(saved[0].endedAt, greaterThanOrEqualTo(saved[0].startedAt));
    expect(saved[1].startedAt, greaterThanOrEqualTo(saved[0].endedAt));
    expect(saved[1].endedAt, greaterThanOrEqualTo(saved[1].startedAt));
    expect(saved.map((r) => (r.inputTokens, r.outputTokens, r.cachedInputTokens)), [(0, 0, 0), (null, null, null)]);
    expect(log.take(9821), saved);
    expect(log.take(9821), isEmpty);
  });

  test('two invocations on one task keep both ordinal-one receipts and old hosts stay unassociated', () async {
    bridge = PhoneOperatorBridge(
      requestLog: log,
      loadModel: (_) async => model,
      clientFactory: () => MockClient((_) async => response('{"handoff":"需要用户补充目标"}\n')),
    )..attach();
    for (final id in ['362740e1-7011-477e-9004-575d934a99dd', '82fe07ae-f1a1-47d9-a1ac-29c04a53ec59']) {
      await push('operatorStart', {...start(id), 'traceProcessId': traceProcess});
    }
    await push('operatorStart', start('old-host'));
    final saved = log.peek(73, traceProcessId: traceProcess);
    expect(saved.map((receipt) => receipt.requestId), [
      '362740e1-7011-477e-9004-575d934a99dd/1',
      '82fe07ae-f1a1-47d9-a1ac-29c04a53ec59/1',
    ]);
    expect(log.peek(73, traceProcessId: traceProcess), saved);
    expect(log.take(73), hasLength(3));
  });

  test('a failed startup retains the native observation without generating a model receipt', () async {
    bridge = PhoneOperatorBridge(requestLog: log, loadModel: (_) => throw StateError('private diagnostic'))..attach();
    final out = await push('operatorStart', start('startup')) as Map;
    expect(out['isError'], true);
    for (final text in ['快档启动失败', '查看详情', page('s1', '列表')]) {
      expect(out['text'], contains(text));
    }
    expect(out['text'], isNot(contains('private diagnostic')));
    expect(log.take(73), isEmpty);
  });

  test('an invalid native task number is rejected before a model request or phone action', () async {
    bridge = PhoneOperatorBridge(requestLog: log, loadModel: (_) => fail('invalid task reached configuration'))
      ..attach();
    for (final invalid in [null, '73', 0, -1]) {
      await expectLater(push('operatorStart', {...start('bad'), 'taskId': invalid}), throwsA(isA<PlatformException>()));
    }
    expect(calls.map((c) => c.method), ['operatorReady']);
    expect(log.take(73), isEmpty);
  });

  test('cancelling one invocation during model resolution leaves the other session usable', () async {
    final firstLookup = Completer<PhoneOperatorModel?>();
    final entered = Completer<void>();
    bridge = PhoneOperatorBridge(
      requestLog: log,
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
    final cancelled = await first as Map;
    expect(cancelled['isError'], false);
    for (final line in ['查看详情', '中止', '尚无已确认动作', page('s1', '列表')]) {
      expect(cancelled['text'], contains(line));
    }
    firstLookup.complete(model);
    final second = await push('operatorStart', start('second')) as Map;
    expect(second['isError'], false);
    expect(second['text'], contains('需要用户补充目标'));
    expect(calls.where((c) => c.method == 'operatorAbort'), isEmpty);
    expect(calls.where((c) => c.method == 'operatorStep'), isEmpty);
  });

  test('cancelling an initial full read keeps its latest public screen without retrying', () async {
    final reading = Completer<void>();
    final receipt = Completer<Map<String, Object?>>();
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'operatorStep') {
        reading.complete();
        return receipt.future;
      }
      if (call.method == 'operatorAbort') receipt.complete({'text': page('s2', '补读详情'), 'isError': false});
      return true;
    });
    bridge = PhoneOperatorBridge(
      requestLog: log,
      loadModel: (_) async => model,
      clientFactory: () => fail('model must wait for the initial read'),
    )..attach();
    final active = push('operatorStart', {
      ...start('starting'),
      'initialOutput': {'text': '屏幕 s1 · 仅变化', 'isError': false},
    });
    await reading.future;
    bridge.dispose();
    final result = await active as Map;
    expect(result['isError'], false);
    for (final line in ['查看详情', '中止', '尚无已确认动作', page('s2', '补读详情')]) {
      expect(result['text'], contains(line));
    }
    expect(result['text'], isNot(contains('仅变化')));
    expect(calls.where((c) => c.method == 'operatorStep').map((c) => c.arguments['name']), ['screen']);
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
        requestLog: log,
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
      final requestReceipt = log.take(73).single;
      expect(requestReceipt.requestId, 'old/1');
      expect(requestReceipt.outcome, PhoneOperatorRequestOutcome.cancelled);
      expect(
        (requestReceipt.inputTokens, requestReceipt.outputTokens, requestReceipt.cachedInputTokens),
        (null, null, null),
      );
    },
  );

  test('an exhausted native budget starts neither key lookup nor a step', () async {
    bridge = PhoneOperatorBridge(requestLog: log, loadModel: (_) => fail('budget expired before configuration'))
      ..attach();
    final result = await push('operatorStart', start('expired', budget: 0)) as Map;
    expect(result['isError'], false);
    for (final line in ['查看详情', '中止', '尚无已确认动作', page('s1', '列表')]) {
      expect(result['text'], contains(line));
    }
    expect(calls.map((c) => c.method), ['operatorReady', 'operatorAbort']);
  });
}
