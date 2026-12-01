import 'dart:async';

import 'phone_operator_receipts.dart';

class PhoneOperatorRequestLog {
  final _tasks = <int, List<({String? traceProcessId, PhoneOperatorRequestReceipt receipt})>>{};
  final _events = StreamController<PhoneOperatorRequestReceipt>.broadcast();
  // The same native task can invoke the operator again, including after a handler rebuild.
  final _clock = Stopwatch()..start();

  Stream<PhoneOperatorRequestReceipt> get events => _events.stream;
  Duration now() => _clock.elapsed;

  void record(PhoneOperatorRequestReceipt receipt, {String? traceProcessId}) {
    if (_events.isClosed) return;
    (_tasks[receipt.nativeTaskId] ??= []).add((traceProcessId: traceProcessId, receipt: receipt));
    _events.add(receipt);
  }

  /// A stable, non-consuming view. An old native task number alone is not an identity.
  List<PhoneOperatorRequestReceipt> peek(int nativeTaskId, {required String traceProcessId}) => List.unmodifiable([
    for (final row in _tasks[nativeTaskId] ?? const [])
      if (row.traceProcessId == traceProcessId) row.receipt,
  ]);

  /// Removes only the receipts already recorded for this native task. Later requests can still arrive.
  List<PhoneOperatorRequestReceipt> take(int nativeTaskId) => [
    for (final row in _tasks.remove(nativeTaskId) ?? const []) row.receipt,
  ];

  void dispose() {
    _tasks.clear();
    unawaited(_events.close());
  }
}
