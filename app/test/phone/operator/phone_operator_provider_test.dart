import 'dart:async';

import 'package:dsh_app/phone/operator/phone_operator_bridge.dart';
import 'package:dsh_app/phone/operator/phone_operator_settings.dart';
import 'package:dsh_app/state/connection_state.dart';
import 'package:dsh_app/state/hosts_state.dart';
import 'package:dsh_app/state/settings_state.dart';
import 'package:dsh_client/dsh_client.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';

class _Local extends LocalConnectionController {
  _Local(this.connection);
  final HostConnection connection;
  @override
  Future<HostConnection?> build() async => connection;
}

class _Visible extends ActiveHostController {
  @override
  HostRef build() => HostRef.local;
  @override
  void select(HostRef host) => state = host;
}

class _Settings extends SettingsController {
  @override
  AppSettings build() => const AppSettings();
}

class _Preference extends PhoneOperatorModelPreference {
  @override
  Future<ModelSelection?> build() async => null;
}

class _Mux extends Fake implements DshMux {
  final changes = StreamController<DshConnectionState>.broadcast(sync: true);
  @override
  DshConnectionState state = DshConnectionState.idle;
  @override
  MuxGeneration? get generation => null;
  @override
  Stream<DshConnectionState> get states => changes.stream;
}

class _LocalClient extends Fake implements DshClient {
  @override
  final _Mux mux = _Mux();
  final updates = StreamController<HostEvent>.broadcast(sync: true);
  @override
  Stream<HostEvent> get hostEvents => updates.stream;
}

void main() {
  TestWidgetsFlutterBinding.ensureInitialized();

  test(
    'remote chat selection leaves the local operator ready; local provider edits and connection loss revoke it',
    () async {
      final messenger = TestDefaultBinaryMessengerBinding.instance.defaultBinaryMessenger;
      final registrations = <bool>[];
      messenger.setMockMethodCallHandler(PhoneOperatorBridge.channel, (MethodCall call) async {
        expect(call.method, 'operatorReady');
        registrations.add((call.arguments as Map?)?['ready'] != false);
        return registrations.last;
      });
      final client = _LocalClient();
      final container = ProviderContainer(
        overrides: [
          activeHostProvider.overrideWith(_Visible.new),
          settingsProvider.overrideWith(_Settings.new),
          localConnectionProvider.overrideWith(() => _Local(HostConnection(client: client, isLocal: true))),
          phoneOperatorModelPreferenceProvider.overrideWith(_Preference.new),
        ],
      );
      try {
        await container.read(localConnectionProvider.future);
        await container.read(phoneOperatorModelPreferenceProvider.future);
        container.listen(phoneOperatorBridgeProvider, (_, _) {});
        await container.pump();
        expect(registrations, [true]);
        container.read(activeHostProvider.notifier).select(const HostRef.ssh('remote'));
        await container.pump();
        expect(registrations, [true]);
        client.updates.add(const SettingsUpdatedEvent('llm-deepseek', 2));
        await container.pump();
        expect(registrations, [true, false, true]);
        client.mux.state = DshConnectionState.reconnecting;
        client.mux.changes.add(client.mux.state);
        await container.pump();
        expect(registrations, [true, false, true, false]);
      } finally {
        container.dispose();
        await client.updates.close();
        await client.mux.changes.close();
        messenger.setMockMethodCallHandler(PhoneOperatorBridge.channel, null);
      }
    },
  );
}
