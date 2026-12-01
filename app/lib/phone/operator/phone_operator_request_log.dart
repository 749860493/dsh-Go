import 'dart:async';

import 'phone_operator_receipts.dart';

class PhoneOperatorRequestLog {
  final _tasks = <int, List<PhoneOperatorRequestReceipt>>{};
  final _events = StreamController<PhoneOperatorRequestReceipt>.broadcast();
  // The same native task can invoke the operator again, including after a handler rebuild.
  final _clock = Stopwatch()..start();

  Stream<PhoneOperatorRequestReceipt> get events => _events.stream;
  Duration now() => _clock.elapsed;

  void record(PhoneOperatorRequestReceipt receipt) {
    if (_events.isClosed) return;
    (_tasks[receipt.nativeTaskId] ??= []).add(receipt);
    _events.add(receipt);
  }

  /// Removes only the receipts already recorded for this native task. Later requests can still arrive.
  List<PhoneOperatorRequestReceipt> take(int nativeTaskId) => _tasks.remove(nativeTaskId) ?? const [];

  void dispose() {
    _tasks.clear();
    unawaited(_events.close());
  }
}
