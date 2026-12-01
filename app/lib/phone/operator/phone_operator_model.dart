import 'dart:async';
import 'dart:convert';

import 'package:http/http.dart' as http;

import 'phone_operator_loop.dart';

enum PhoneOperatorProtocol { messages, completions, responses }

/// A request-local view of a model already configured by the person. Never
/// persist this object or include its headers in an error or task transcript.
final class PhoneOperatorModel {
  const PhoneOperatorModel({
    required this.endpoint,
    required this.protocol,
    required this.model,
    required this.apiKey,
    this.headers = const {},
    this.thinkingOff = const {},
    this.maxTokensField = 'max_completion_tokens',
    this.maxOutputTokens = 800,
    this.supportsImages = false,
  });

  final Uri endpoint;
  final PhoneOperatorProtocol protocol;
  final String model;
  final String apiKey;
  final Map<String, String> headers;
  // Derived from this configured provider's off mapping, never model output.
  final Map<String, Object?> thinkingOff;
  final String maxTokensField;
  final int maxOutputTokens;
  final bool supportsImages;

  Map<String, Object?> body(String rules, String context) => switch (protocol) {
    PhoneOperatorProtocol.messages => {
      'model': model,
      'system': rules,
      'messages': [
        {'role': 'user', 'content': context},
      ],
      'max_tokens': maxOutputTokens,
      'thinking': {'type': 'disabled'},
      'stream': true,
    },
    PhoneOperatorProtocol.completions => {
      'model': model,
      'messages': [
        {'role': 'system', 'content': rules},
        {'role': 'user', 'content': context},
      ],
      maxTokensField: maxOutputTokens,
      ...thinkingOff,
      'stream': true,
    },
    PhoneOperatorProtocol.responses => {
      'model': model,
      'instructions': rules,
      'input': [
        {'role': 'user', 'content': context},
      ],
      'max_output_tokens': maxOutputTokens,
      ...thinkingOff,
      'stream': true,
    },
  };
}

final class PhoneOperatorModelError implements Exception {
  const PhoneOperatorModelError(this.code, [this.status]);
  final String code;
  final int? status;

  @override
  String toString() => 'PhoneOperatorModelError($code${status == null ? '' : ', $status'})';
}

/// Emits only text deltas. A clean end means the provider explicitly completed
/// this response; EOF, refusal, tool calls and output truncation are errors.
/// The caller may already have executed an earlier line when one occurs.
Stream<String> streamPhoneOperatorModel({
  required PhoneOperatorModel model,
  required String rules,
  required String context,
  required PhoneOperatorCancellation cancellation,
  http.Client Function()? clientFactory,
  Duration idleTimeout = const Duration(seconds: 45),
}) async* {
  if (cancellation.isCancelled) return;
  final client = (clientFactory ?? http.Client.new)();
  final removeCancel = cancellation.onCancel(client.close);
  final request = http.Request('POST', model.endpoint)
    ..followRedirects = false
    ..headers.addAll({
      'content-type': 'application/json',
      'accept': 'text/event-stream',
      if (model.protocol == PhoneOperatorProtocol.messages) ...{
        if (model.apiKey.isNotEmpty) 'x-api-key': model.apiKey,
        'anthropic-version': '2023-06-01',
      } else if (model.apiKey.isNotEmpty)
        'authorization': 'Bearer ${model.apiKey}',
      ...model.headers,
    })
    ..body = jsonEncode(model.body(rules, context));
  try {
    final response = await client.send(request).timeout(const Duration(seconds: 30));
    if (cancellation.isCancelled) return;
    if (response.statusCode != 200) {
      // Upstream bodies can contain credentials or request content. The status
      // is enough to hand back without copying those bodies into the dialogue.
      throw PhoneOperatorModelError('http_error', response.statusCode);
    }
    final wire = _PhoneOperatorWire(model.protocol);
    await for (final data in _eventData(response.stream.timeout(idleTimeout))) {
      if (cancellation.isCancelled) return;
      final text = wire.add(data);
      if (text != null && text.isNotEmpty) yield text;
      if (wire.complete) return;
    }
    throw const PhoneOperatorModelError('incomplete');
  } on PhoneOperatorModelError {
    rethrow;
  } on FormatException {
    throw const PhoneOperatorModelError('invalid_response');
  } on TimeoutException {
    throw const PhoneOperatorModelError('timeout');
  } on Object {
    if (!cancellation.isCancelled) throw const PhoneOperatorModelError('network_error');
  } finally {
    removeCancel();
    client.close();
  }
}

Stream<String> _eventData(Stream<List<int>> bytes) async* {
  final data = <String>[];
  await for (final line in _boundedEvents(bytes).transform(utf8.decoder).transform(const LineSplitter())) {
    if (line.isEmpty) {
      if (data.isNotEmpty) yield data.join('\n');
      data.clear();
    } else if (line.startsWith('data:')) {
      final value = line.substring(5);
      data.add(value.startsWith(' ') ? value.substring(1) : value);
    }
  }
  if (data.isNotEmpty) throw const PhoneOperatorModelError('incomplete');
}

// Bound the physical bytes before LineSplitter can buffer an unfinished line.
// Count all fields and delimiters, including an event made of empty data rows.
// This is a local resource cap, not a claimed provider limit.
Stream<List<int>> _boundedEvents(Stream<List<int>> source) async* {
  var size = 0;
  var lineHasContent = false;
  var afterCr = false;
  await for (final chunk in source) {
    for (final byte in chunk) {
      if (++size > 256 * 1024) throw const PhoneOperatorModelError('invalid_response');
      if (afterCr && byte == 10) {
        afterCr = false;
        continue;
      }
      if (byte == 10 || byte == 13) {
        if (!lineHasContent) size = 0;
        lineHasContent = false;
        afterCr = byte == 13;
      } else {
        lineHasContent = true;
        afterCr = false;
      }
    }
    yield chunk;
  }
}

final class _PhoneOperatorWire {
  _PhoneOperatorWire(this.protocol);
  final PhoneOperatorProtocol protocol;
  var complete = false;
  String? _stopReason;

  String? add(String data) {
    if (data == '[DONE]') {
      if (protocol != PhoneOperatorProtocol.completions || _stopReason != 'stop') {
        throw const PhoneOperatorModelError('incomplete');
      }
      complete = true;
      return null;
    }
    final raw = jsonDecode(data);
    if (raw is! Map<String, Object?>) throw const PhoneOperatorModelError('invalid_response');
    if (raw['error'] != null || raw['type'] == 'error') {
      throw const PhoneOperatorModelError('provider_error');
    }
    return switch (protocol) {
      PhoneOperatorProtocol.messages => _messages(raw),
      PhoneOperatorProtocol.completions => _completions(raw),
      PhoneOperatorProtocol.responses => _responses(raw),
    };
  }

  String? _messages(Map<String, Object?> value) {
    switch (value['type']) {
      case 'content_block_start':
        final block = value['content_block'];
        if (block is! Map) throw const PhoneOperatorModelError('invalid_response');
        if (block['type'] == 'tool_use') throw const PhoneOperatorModelError('unexpected_tool');
        return block['type'] == 'text' ? _text(block['text']) : null;
      case 'content_block_delta':
        final delta = value['delta'];
        if (delta is! Map) throw const PhoneOperatorModelError('invalid_response');
        if (delta['type'] == 'input_json_delta') throw const PhoneOperatorModelError('unexpected_tool');
        return delta['type'] == 'text_delta' ? _text(delta['text']) : null;
      case 'message_delta':
        final delta = value['delta'];
        if (delta is! Map) throw const PhoneOperatorModelError('invalid_response');
        if (delta['stop_reason'] case final String reason) _stopReason = reason;
      case 'message_stop':
        if (_stopReason != 'end_turn' && _stopReason != 'stop_sequence') {
          throw const PhoneOperatorModelError('incomplete');
        }
        complete = true;
    }
    return null;
  }

  String? _completions(Map<String, Object?> value) {
    final choices = value['choices'];
    if (choices is! List) throw const PhoneOperatorModelError('invalid_response');
    if (choices.isEmpty) return null; // An optional usage-only trailer.
    if (choices.length != 1 || choices.first is! Map) throw const PhoneOperatorModelError('invalid_response');
    final choice = choices.first as Map;
    final delta = choice['delta'];
    if (delta is! Map) throw const PhoneOperatorModelError('invalid_response');
    if (delta['tool_calls'] != null || delta['function_call'] != null) {
      throw const PhoneOperatorModelError('unexpected_tool');
    }
    if (delta['refusal'] case final String refusal when refusal.isNotEmpty) {
      throw const PhoneOperatorModelError('refused');
    }
    if (choice['finish_reason'] case final String reason) {
      if (reason != 'stop') throw const PhoneOperatorModelError('incomplete');
      _stopReason = reason;
    }
    final content = delta['content'];
    return content == null ? null : _text(content);
  }

  String? _responses(Map<String, Object?> value) {
    switch (value['type']) {
      case 'response.output_text.delta':
        return _text(value['delta']);
      case 'response.refusal.delta':
      case 'response.refusal.done':
        throw const PhoneOperatorModelError('refused');
      case 'response.output_item.added':
        final item = value['item'];
        if (item is Map && item['type'] == 'function_call') throw const PhoneOperatorModelError('unexpected_tool');
      case 'response.failed':
      case 'response.incomplete':
        throw const PhoneOperatorModelError('incomplete');
      case 'response.completed':
        final response = value['response'];
        if (response is! Map || response['status'] != 'completed') {
          throw const PhoneOperatorModelError('invalid_response');
        }
        complete = true;
    }
    return null;
  }

  String _text(Object? value) {
    if (value is! String) throw const PhoneOperatorModelError('invalid_response');
    return value;
  }
}
