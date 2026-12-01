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
  'background': false,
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

class _ClosingClient extends MockClient {
  _ClosingClient(super.handler, this.onClose);
  final void Function() onClose;

  @override
  void close() {
    onClose();
    throw StateError('fixture close failure');
  }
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

  test('completed rounds reuse one client only within their operator invocation', () async {
    var clients = 0, closes = 0, posts = 0, reads = 0;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method == 'operatorStep') return {'text': page('s${++reads + 1}', 'Page $reads'), 'isError': false};
      return true;
    });
    bridge = PhoneOperatorBridge(
      requestLog: log,
      loadModel: (_) async => model,
      clientFactory: () {
        clients++;
        return _ClosingClient((request) async {
          posts++;
          return response(posts % 4 == 0 ? '{"handoff":"finished"}\n' : '{"do":"read"}\n');
        }, () => closes++);
      },
    )..attach();
    for (final id in ['first', 'second']) {
      final result = await push('operatorStart', start(id)) as Map;
      expect(result['text'], contains('finished'));
    }
    expect(posts, 8);
    expect(reads, 6);
    expect(clients, 2);
    expect(closes, 2);
    expect(log.take(73), hasLength(8));
  });

  test('only the current native ordinary tap can release the next buffered action without an expectation', () async {
    final actions = <String>[], rules = <String>[];
    var action = 'tap';
    Object? classification;
    messenger.setMockMethodCallHandler(channel, (call) async {
      if (call.method != 'operatorStep') return true;
      final step = (call.arguments['arguments']['steps'] as List).single as Map;
      actions.add(step['do'] as String);
      return {
        'text': '完成 1 步',
        'isError': false,
        'postScreenConfirmed': true,
        'targetSensitive': ?classification,
        'planResult': {
          'outcome': 'done',
          'stopped_at': null,
          'candidates': <Object?>[],
          'screen': page('s${actions.length + 1}', '详情'),
          'steps': [
            {
              'step': 1,
              'do': step['do'],
              'resolved': {'text': '继续'},
              'skipped': false,
            },
          ],
        },
      };
    });
    bridge = PhoneOperatorBridge(
      requestLog: log,
      loadModel: (_) async => model,
      clientFactory: () => MockClient((request) async {
        rules.add((jsonDecode(request.body)['messages'] as List).first['content'] as String);
        final first = action == 'tap'
            ? {
                'do': 'tap',
                'on': {'text': '继续'},
              }
            : {'do': 'type', 'text': '内容', 'submit': true};
        return response('${jsonEncode(first)}\n{"do":"key","key":"back"}\n{"handoff":"后续步骤已收到"}\n');
      }),
    )..attach();
    for (final (kind, risk, capability, allowed) in [
      ('tap', false, true, true),
      ('tap', true, true, false),
      ('tap', null, true, false),
      ('tap', 'false', true, false),
      ('tap', false, 'true', false),
      ('type', false, true, false),
    ]) {
      action = kind;
      classification = risk;
      actions.clear();
      final result = await push('operatorStart', {
        ...start('classification'),
        'supportsRun': true,
        'runResultVersion': 1,
        'supportsTargetSensitivity': capability,
      }) as Map;
      expect(actions, allowed ? [kind, 'key'] : [kind], reason: '$kind/$risk/$capability');
      expect(result['text'], contains(allowed ? '后续步骤已收到' : 'unknown'));
      expect(rules.last.contains('每次 tap 都要带 expect'), capability != true);
    }
    expect(rules, hasLength(6));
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
    // Older native bridges always supplied a main-screen observation without a route field.
    final result = await push('operatorStart', start('one')..remove('background')) as Map;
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

  for (final version in <Object?>[null, 1, 1.0, 2]) {
    test('selects native run only for advertised typed contract version ${version.runtimeType}/$version', () async {
      final typed = version is int && version == 1;
      final rules = <String>[];
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        if (call.method != 'operatorStep') return true;
        final args = call.arguments as Map;
        expect(args['name'], typed ? 'run' : 'key');
        if (typed) {
          expect(args['arguments'], {
            'screen': 'main',
            'steps': [
              {'do': 'key', 'key': 'back'},
            ],
          });
        }
        return {
          'text': page('s3', typed ? '无关工具文案' : '详情'),
          'isError': false,
          if (typed) 'postScreenConfirmed': true,
          if (typed)
            'planResult': {
              'outcome': 'done',
              'stopped_at': null,
              'screen': page('s2', '详情'),
              'candidates': [],
              'steps': [
                {'step': 1, 'do': 'key', 'skipped': false, 'resolved': null},
              ],
            },
        };
      });
      bridge = PhoneOperatorBridge(
        requestLog: log,
        loadModel: (_) async => model,
        clientFactory: () => MockClient((request) async {
          final system = (jsonDecode(request.body)['messages'] as List).first['content'] as String;
          rules.add(system);
          expect(system.contains('每次 tap 都要带 expect'), typed);
          return response(
            rules.length == 1 ? '{"do":"key","key":"back"}\n' : '{"done":true,"evidence":["[1] 文本 详情"]}\n',
          );
        }),
      )..attach();
      final result =
          await push('operatorStart', {...start('version'), 'supportsRun': true, 'runResultVersion': ?version}) as Map;
      expect(result['text'], contains('证据：\n  [1] 文本 详情'));
      expect(log.take(73), hasLength(2));
      expect(rules.toSet(), hasLength(1));
      expect(calls.where((c) => c.method == 'operatorStep'), hasLength(1));
    });
  }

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

  for (final initial in ['屏幕 b1 · 后台屏 · 空闲，用 open 打开应用', '屏幕 b2 · 后台屏 · 现在没有应用界面。可以用 open 重新打开应用。']) {
    test('an incomplete background observation stays on its native route: $initial', () async {
      var requests = 0;
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        if (call.method == 'operatorStep') {
          final background = call.arguments['arguments']['background'] == true;
          return {'text': background ? initial : page('s2', '前台页面'), 'isError': false};
        }
        return true;
      });
      bridge = PhoneOperatorBridge(
        requestLog: log,
        loadModel: (_) async => model,
        clientFactory: () => MockClient((_) async {
          requests++;
          return response('{"done":true,"evidence":["[1] 文本 前台页面"]}\n');
        }),
      )..attach();
      final result = await push('operatorStart', {
        ...start('background'),
        'background': true,
        'initialOutput': {'text': initial, 'isError': false},
      }) as Map;
      expect(requests, 0);
      final reads = calls.where((call) => call.method == 'operatorStep').toList();
      expect(reads, hasLength(1));
      expect(reads.single.arguments['name'], 'screen');
      expect(reads.single.arguments['arguments'], {'image': false, 'background': true});
      expect(result['text'], contains(initial));
      expect(result['text'], isNot(contains('前台页面')));
    });
  }

  test('a background delta gets one same-route full read before the model can finish', () async {
    messenger.setMockMethodCallHandler(channel, (call) async {
      calls.add(call);
      if (call.method == 'operatorStep') {
        final background = call.arguments['arguments']['background'] == true;
        return {'text': page(background ? 'b2' : 's2', background ? '后台详情' : '前台页面'), 'isError': false};
      }
      return true;
    });
    bridge = PhoneOperatorBridge(
      requestLog: log,
      loadModel: (_) async => model,
      clientFactory: () => MockClient((request) async {
        final body = jsonDecode(request.body) as Map;
        expect((body['messages'] as List).last['content'], contains('屏幕 b2'));
        return response('{"done":true,"evidence":["[1] 文本 后台详情"]}\n');
      }),
    )..attach();
    final result = await push('operatorStart', {
      ...start('background-delta'),
      'background': true,
      'initialOutput': {'text': '屏幕 b1 · 后台屏 · 仅变化', 'isError': false},
    }) as Map;
    expect(result['text'], contains('证据：\n  [1] 文本 后台详情'));
    expect(calls.where((call) => call.method == 'operatorStep'), hasLength(1));
  });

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
    final end = await push('operatorStart', {...start('mixed'), 'taskId': 9821}) as Map;
    expect(end['isError'], false);
    expect(count, 2);
    final saved = log.take(9821);
    expect(saved, await published);
    expect(saved.map((r) => r.requestId), ['mixed/1', 'mixed/2']);
    expect(saved.every((r) => r.nativeTaskId == 9821 && r.outcome == PhoneOperatorRequestOutcome.success), true);
    expect(saved[0].endedAt, greaterThanOrEqualTo(saved[0].startedAt));
    expect(saved[1].startedAt, greaterThanOrEqualTo(saved[0].endedAt));
    expect(saved[1].endedAt, greaterThanOrEqualTo(saved[1].startedAt));
    expect(saved.map((r) => (r.inputTokens, r.outputTokens, r.cachedInputTokens)), [(0, 0, 0), (null, null, null)]);
    expect(log.take(9821), isEmpty);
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

  test('a restricted initial follow-up never falls back to the former screen, including during cancellation', () async {
    for (final cancel in [false, true]) {
      final reading = Completer<void>();
      final receipt = Completer<Map<String, Object>>();
      messenger.setMockMethodCallHandler(channel, (call) async {
        calls.add(call);
        if (call.method == 'operatorStep') {
          reading.complete();
          return receipt.future;
        }
        return true;
      });
      bridge = PhoneOperatorBridge(
        requestLog: log,
        loadModel: (_) async => model,
        clientFactory: () => fail('a refused screen cannot start a model request'),
      )..attach();
      final id = 'filtered-$cancel';
      final active = push('operatorStart', {
        ...start(id),
        'initialOutput': {'text': '屏幕 s1 · earlier-private-info', 'isError': false},
      });
      await reading.future;
      if (cancel) await push('operatorCancel', {'invocation': id});
      receipt.complete({'text': '没有读取这个屏幕的内容。', 'isError': true, 'readRestricted': true});
      final response = await active as Map;
      expect(response['text'], isNot(contains('earlier-private-info')));
      if (!cancel) expect(response['text'], contains('没有读取这个屏幕的内容'));
      bridge.dispose();
    }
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
