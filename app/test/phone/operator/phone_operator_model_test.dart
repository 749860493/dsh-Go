import 'dart:async';
import 'dart:convert';

import 'package:dsh_app/phone/operator/phone_operator_loop.dart';
import 'package:dsh_app/phone/operator/phone_operator_model.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;

class _Client extends http.BaseClient {
  _Client(this.response);
  final Future<http.StreamedResponse> response;
  final sent = Completer<http.Request>();
  bool closed = false;

  @override
  Future<http.StreamedResponse> send(http.BaseRequest request) {
    sent.complete(request as http.Request);
    return response;
  }

  @override
  void close() => closed = true;
}

PhoneOperatorModel _model(PhoneOperatorProtocol protocol) => PhoneOperatorModel(
  endpoint: Uri.parse('https://model.example.invalid/v1/messages'),
  protocol: protocol,
  model: 'configured-model',
  apiKey: 'fixture-key',
);

List<int> _event(Object value) => utf8.encode('data: ${value is String ? value : jsonEncode(value)}\n\n');

Stream<String> _stream(_Client client, PhoneOperatorProtocol protocol, [PhoneOperatorCancellation? cancel]) =>
    streamPhoneOperatorModel(
      model: _model(protocol),
      rules: 'rules',
      context: 'context',
      cancellation: cancel ?? PhoneOperatorCancellation(),
      clientFactory: () => client,
    );

void main() {
  test('text reaches the consumer before the final Messages event exists', () async {
    final chunks = StreamController<List<int>>();
    final client = _Client(Future.value(http.StreamedResponse(chunks.stream, 200)));
    final iterator = StreamIterator(_stream(client, PhoneOperatorProtocol.messages));
    final first = iterator.moveNext();
    final request = await client.sent.future;
    expect(jsonDecode(request.body), containsPair('thinking', {'type': 'disabled'}));
    expect(request.headers['x-api-key'], 'fixture-key');
    expect(request.followRedirects, isFalse);
    chunks.add(
      _event({
        'type': 'content_block_delta',
        'delta': {'type': 'text_delta', 'text': '{"do":"read"}\n'},
      }),
    );
    expect(await first, isTrue);
    expect(iterator.current, '{"do":"read"}\n');
    final finished = iterator.moveNext();
    chunks.add(
      _event({
        'type': 'message_delta',
        'delta': {'stop_reason': 'end_turn'},
      }),
    );
    chunks.add(_event({'type': 'message_stop'}));
    expect(await finished, isFalse);
    await chunks.close();
    expect(client.closed, isTrue);
  });

  test('truncated provider output errors even after a valid done JSON line', () async {
    final events = [
      {
        'type': 'content_block_delta',
        'delta': {'type': 'text_delta', 'text': '{"done":true,"evidence":["[1] saved"]}\n'},
      },
      {
        'type': 'message_delta',
        'delta': {'stop_reason': 'max_tokens'},
      },
      {'type': 'message_stop'},
    ];
    final client = _Client(Future.value(http.StreamedResponse(Stream.fromIterable(events.map(_event)), 200)));
    await expectLater(
      _stream(client, PhoneOperatorProtocol.messages).toList(),
      throwsA(isA<PhoneOperatorModelError>()),
    );
  });

  test('a quiet EOF never means a successful model response', () async {
    for (final protocol in PhoneOperatorProtocol.values) {
      final client = _Client(Future.value(http.StreamedResponse(const Stream.empty(), 200)));
      await expectLater(_stream(client, protocol).toList(), throwsA(isA<PhoneOperatorModelError>()));
      expect(client.closed, isTrue);
    }
  });

  test('Completions keeps deltas and requires stop plus DONE', () async {
    final client = _Client(
      Future.value(
        http.StreamedResponse(
          Stream.fromIterable([
            _event({
              'choices': [
                {
                  'index': 0,
                  'delta': {'role': 'assistant', 'content': ''},
                  'finish_reason': null,
                },
              ],
            }),
            _event({
              'choices': [
                {
                  'index': 0,
                  'delta': {'content': '{"do":"read"}\n'},
                  'finish_reason': null,
                },
              ],
            }),
            _event({
              'choices': [
                {'index': 0, 'delta': {}, 'finish_reason': 'stop'},
              ],
            }),
            _event('[DONE]'),
          ]),
          200,
        ),
      ),
    );
    expect(await _stream(client, PhoneOperatorProtocol.completions).toList(), ['{"do":"read"}\n']);
    final request = await client.sent.future;
    expect(request.headers['authorization'], 'Bearer fixture-key');
    final missingStop = _Client(Future.value(http.StreamedResponse(Stream.value(_event('[DONE]')), 200)));
    await expectLater(
      _stream(missingStop, PhoneOperatorProtocol.completions).toList(),
      throwsA(isA<PhoneOperatorModelError>()),
    );
  });

  test('Responses only completes at a completed response event', () async {
    final client = _Client(
      Future.value(
        http.StreamedResponse(
          Stream.fromIterable([
            _event({'type': 'response.output_text.delta', 'delta': '{"do":"read"}\n'}),
            _event({
              'type': 'response.completed',
              'response': {'status': 'completed'},
            }),
          ]),
          200,
        ),
      ),
    );
    expect(await _stream(client, PhoneOperatorProtocol.responses).toList(), ['{"do":"read"}\n']);
    final refused = _Client(
      Future.value(
        http.StreamedResponse(Stream.value(_event({'type': 'response.refusal.delta', 'delta': 'refused'})), 200),
      ),
    );
    await expectLater(
      _stream(refused, PhoneOperatorProtocol.responses).toList(),
      throwsA(isA<PhoneOperatorModelError>()),
    );
  });

  test('SSE data is reassembled across UTF8 byte and event line boundaries', () async {
    final bytes = utf8.encode(
      'data: {"type":"content_block_delta",\n'
      'data: "delta":{"type":"text_delta","text":"你好"}}\n\n'
      'data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}\n\n'
      'data: {"type":"message_stop"}\n\n',
    );
    final client = _Client(
      Future.value(
        http.StreamedResponse(
          Stream.fromIterable([
            for (final byte in bytes) [byte],
          ]),
          200,
        ),
      ),
    );
    expect(await _stream(client, PhoneOperatorProtocol.messages).toList(), ['你好']);
  });

  test('cancel closes the physical request and does not expose late text', () async {
    final pending = Completer<http.StreamedResponse>();
    final client = _Client(pending.future);
    final cancel = PhoneOperatorCancellation();
    final result = _stream(client, PhoneOperatorProtocol.messages, cancel).toList();
    await client.sent.future;
    cancel.cancel();
    expect(client.closed, isTrue);
    pending.complete(http.StreamedResponse(Stream.value(_event({'type': 'message_stop'})), 200));
    expect(await result, isEmpty);
  });

  test('HTTP errors include the status without retaining an upstream body', () async {
    final client = _Client(Future.value(http.StreamedResponse(Stream.value(utf8.encode('secret body')), 429)));
    try {
      await _stream(client, PhoneOperatorProtocol.messages).toList();
      fail('expected error');
    } on PhoneOperatorModelError catch (error) {
      expect(error.status, 429);
      expect(error.toString(), isNot(contains('secret')));
    }
    expect(client.closed, isTrue);
  });

  test('an oversized unfinished SSE line fails before transport EOF', () async {
    final chunks = StreamController<List<int>>();
    final client = _Client(Future.value(http.StreamedResponse(chunks.stream, 200)));
    final result = expectLater(
      _stream(client, PhoneOperatorProtocol.messages).drain<void>(),
      throwsA(isA<PhoneOperatorModelError>().having((value) => value.code, 'code', 'invalid_response')),
    );
    await client.sent.future;
    chunks.add(List.filled(256 * 1024 + 1, 120));
    await result;
    expect(client.closed, isTrue);
    await chunks.close();
  });

  test('empty data fields count toward the physical event limit', () async {
    final chunks = StreamController<List<int>>();
    final client = _Client(Future.value(http.StreamedResponse(chunks.stream, 200)));
    final result = expectLater(
      _stream(client, PhoneOperatorProtocol.messages).drain<void>(),
      throwsA(isA<PhoneOperatorModelError>().having((value) => value.code, 'code', 'invalid_response')),
    );
    await client.sent.future;
    chunks.add(utf8.encode(List.filled(44000, 'data:\n').join()));
    await result;
    expect(client.closed, isTrue);
    await chunks.close();
  });
}
