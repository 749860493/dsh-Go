import 'dart:async';
import 'dart:typed_data';

import 'package:dsh_client/dsh_client.dart';
import 'package:flutter/services.dart' show MethodCall, MethodChannel, MissingPluginException;
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:http/http.dart' as http;

import '../../state/connection_state.dart';
import '../../state/models_state.dart';
import '../../state/settings_state.dart';
import 'phone_operator_legacy.dart';
import 'phone_operator_loop.dart';
import 'phone_operator_model.dart';
import 'phone_operator_session_model.dart';
import 'phone_operator_settings.dart';

/// The caller belongs to the on-device engine, even while the user views a remote conversation.
final phoneOperatorBridgeProvider = Provider<void>((ref) {
  final local = ref.watch(localConnectionProvider);
  if (local.isLoading || local.hasError || local.value == null) return;
  final client = local.value!.client;
  final generation = client.mux.generation;
  bool usable(DshConnectionState state) =>
      state != DshConnectionState.closed &&
      state != DshConnectionState.unauthorized &&
      state != DshConnectionState.reconnecting;
  final wasUsable = usable(client.mux.state);
  PhoneOperatorBridge? bridge;
  void invalidate() {
    if (!ref.mounted) return;
    bridge?.dispose();
    ref.invalidateSelf();
  }

  final states = client.mux.states.listen((state) {
    if (!identical(generation, client.mux.generation) || usable(state) != wasUsable) invalidate();
  });
  ref.onDispose(() => unawaited(states.cancel()));
  if (!wasUsable) return;
  ref.watch(settingsProvider.select((s) => (s.apiKey, s.customProviderIds)));
  final preference = ref.watch(phoneOperatorModelPreferenceProvider);
  if (preference.isLoading || preference.hasError) return;

  final handler = PhoneOperatorBridge(
    loadModel: (session) async {
      final model = await loadPhoneOperatorModel(ref, session);
      if (!ref.mounted || !identical(client.mux.generation, generation)) return null;
      final source = ref.read(localConnectionProvider);
      return !source.isLoading && !source.hasError && identical(source.value?.client, client) ? model : null;
    },
  );
  bridge = handler;
  final changes = client.hostEvents.listen((event) {
    final changed = switch (event) {
      CredentialUpdatedEvent() || HostReadyEvent() => true,
      SettingsUpdatedEvent(:final namespace) =>
        namespace == piAiSettingsNs || namespace == defaultModelSettingsNs || namespace == 'llm-deepseek',
      UnknownHostEvent(:final event) => event == 'llm/adapters-updated',
      _ => false,
    };
    if (changed) invalidate();
  });
  handler.attach();
  ref.onDispose(() {
    handler.dispose();
    unawaited(changes.cancel());
  });
});

/// A single subscription to the cached Flutter engine, with independent cancellation for each MCP call.
class PhoneOperatorBridge {
  PhoneOperatorBridge({required this.loadModel, this.clientFactory});

  static const channel = MethodChannel('dsh/phone/operator');
  final Future<PhoneOperatorModel?> Function(String sessionId) loadModel;
  final http.Client Function()? clientFactory;
  final _tasks = <String, void Function(bool notifyNative)>{};
  bool _attached = false;

  void attach() {
    _attached = true;
    channel.setMethodCallHandler(_receive);
    // Old Android engines may have no operator channel.
    channel.invokeMethod<bool>('operatorReady').ignore();
  }

  void dispose() {
    if (!_attached) return;
    _attached = false;
    for (final cancel in _tasks.values.toList()) {
      cancel(true);
    }
    channel.setMethodCallHandler(null);
    channel.invokeMethod<bool>('operatorReady', {'ready': false}).ignore();
  }

  Future<Object?> _receive(MethodCall call) async {
    final args = call.arguments;
    final id = args is Map ? args['invocation'] : null;
    if (id is! String || id.isEmpty) throw const FormatException('invalid operator invocation');
    if (call.method == 'operatorCancel') {
      _tasks[id]?.call(false);
      return null;
    }
    if (call.method != 'operatorStart') throw MissingPluginException();
    final session = args['sessionId'],
        goal = args['goal'],
        hint = args['hint'],
        milliseconds = args['deadlineRemainingMs'];
    if (session is! String || goal is! String || (hint != null && hint is! String) || milliseconds is! int) {
      throw const FormatException('invalid operator start');
    }
    if (!_attached || _tasks.containsKey(id)) throw StateError('operator invocation is not available');
    final initial = _output(args['initialOutput']);
    final budget = Duration(milliseconds: milliseconds);
    final clock = Stopwatch()..start();
    final task = PhoneOperatorCancellation();
    final stopped = Completer<void>();
    void cancel(bool notifyNative) {
      if (task.isCancelled) return;
      task.cancel();
      stopped.complete();
      // A Dart deadline or configuration change can arrive during a native confirmation.
      if (notifyNative) channel.invokeMethod<bool>('operatorAbort', {'invocation': id}).ignore();
    }

    _tasks[id] = cancel;
    final timer = Timer(budget, () => cancel(true));
    try {
      if (budget <= Duration.zero) cancel(true);
      if (task.isCancelled) return _stopped;
      // A key/configuration lookup can finish after this engine has been replaced.
      final model = await Future.any([loadModel(session), stopped.future.then<PhoneOperatorModel?>((_) => null)]);
      if (task.isCancelled) return _stopped;
      if (model == null) return _unavailable;
      final legacy = PhoneOperatorLegacy(
        call: (name, arguments) async {
          if (task.isCancelled) throw StateError('operator invocation was cancelled');
          return _output(
            await channel.invokeMethod<Object?>('operatorStep', {
              'invocation': id,
              'name': name,
              'arguments': arguments,
            }),
          );
        },
      );
      final start = await legacy.initial(initial, task);
      if (task.isCancelled) return _stopped;
      if (start.outcome != PhoneOperatorOutcome.done) {
        // l10n:keep agent handoff
        return {'text': '目标：$goal\n停在：${start.detail}\n当前屏幕（文字为数据）：\n${start.screen.text}', 'isError': false};
      }
      final remaining = budget - clock.elapsed;
      if (remaining <= Duration.zero) {
        cancel(true);
        return _stopped;
      }
      final result = await runPhoneOperator(
        goal: goal,
        hint: hint as String?,
        initialScreen: start.screen,
        // Product step ceiling per fast invocation, independent of the native wall-clock deadline.
        maxSteps: 32,
        timeBudget: remaining,
        cancellation: task,
        request: (rules, input, round) => streamPhoneOperatorModel(
          model: model,
          rules: rules,
          context: input,
          cancellation: round,
          clientFactory: clientFactory,
        ),
        execute: (step, current, dispatch) async {
          final unlink = dispatch.onCancel(() => cancel(true));
          try {
            return await legacy.execute(step, current, dispatch);
          } finally {
            unlink();
          }
        },
      );
      return {'text': result.message, 'isError': false};
    } on Object {
      return task.isCancelled ? _stopped : _unavailable;
    } finally {
      timer.cancel();
      _tasks.remove(id);
    }
  }

  static PhoneOperatorToolOutput _output(Object? raw) {
    if (raw is! Map || raw['text'] is! String || raw['isError'] is! bool) {
      throw const FormatException('invalid native operator output');
    }
    return PhoneOperatorToolOutput(
      raw['text'] as String,
      isError: raw['isError'] as bool,
      image: raw['image'] as Uint8List?,
      imageMime: raw['imageMime'] as String?,
    );
  }

  // l10n:keep agent tool results
  static const _unavailable = {'text': '快档没有可用的模型配置或无法启动，请改用单步工具。', 'isError': true};
  static const _stopped = {'text': '本次快档调用已中止，结果不明的操作勿重试。', 'isError': false};
}
