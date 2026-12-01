import 'dart:convert';

import 'package:dsh_app/state/connection_state.dart';
import 'package:dsh_app/state/hosts_state.dart';
import 'package:dsh_app/state/sessions_state.dart';
import 'package:dsh_app/ui/remote/remote_screen.dart';
import 'package:dsh_app/ui/shell/system_entry_host.dart';
import 'package:dsh_app/ui/web/web_home.dart';
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:flutter_riverpod/flutter_riverpod.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:shared_preferences/shared_preferences.dart';
import 'package:shared_preferences_platform_interface/shared_preferences_platform_interface.dart';

import '../chat/support/harness.dart';
import 'support/fake_relay.dart';

const _host = SshHostConfig(id: 'ssh-saved', name: 'Saved SSH machine', host: 'machine.example.test', user: 'test');

class _Preferences extends InMemorySharedPreferencesStore {
  _Preferences()
    : super.withData({
        'flutter.${HostsController.prefsKey}': jsonEncode([_host.toJson()]),
      });
  bool unavailable = false;

  @override
  Future<Map<String, Object>> getAll() async {
    if (unavailable) throw StateError('temporary preference failure');
    return super.getAll();
  }
}

void main() {
  late _Preferences store;
  setUp(() {
    final previous = SharedPreferencesStorePlatform.instance;
    store = _Preferences();
    SharedPreferences.resetStatic();
    SharedPreferencesStorePlatform.instance = store;
    addTearDown(() {
      SharedPreferences.resetStatic();
      SharedPreferencesStorePlatform.instance = previous;
    });
  });

  test('an active SSH host with unreadable metadata finishes with a connection error', () async {
    final container = ProviderContainer();
    addTearDown(container.dispose);
    store.unavailable = true;
    container.read(activeHostProvider.notifier).select(HostRef.ssh(_host.id));
    await container.read(hostsProvider.notifier).ready;
    final connection = container.read(activeConnectionProvider);
    expect(connection.hasError, isTrue);
    expect(connection.isLoading, isFalse);
  });

  for (final entry in ['native shortcut', 'web shortcut', 'host list']) {
    testWidgets('$entry re-reads saved hosts after a failed initial load without editing', (tester) async {
      for (final name in ['dsh/shortcuts', 'dsh/share']) {
        final channel = MethodChannel(name);
        tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, (_) async => true);
        addTearDown(() => tester.binding.defaultBinaryMessenger.setMockMethodCallHandler(channel, null));
      }
      final page = ValueNotifier<Widget>(const SizedBox());
      addTearDown(page.dispose);
      await tester.pumpWidget(
        testApp(
          ValueListenableBuilder<Widget>(
            valueListenable: page,
            builder: (_, child, _) => Scaffold(body: child),
          ),
          overrides: [
            ...ChatHarness().overrides,
            relayBackendProvider.overrideWithValue(FakeRelayBackend()),
            hostLinkStatusProvider.overrideWith((ref, host) => Stream.value(HostLinkStatus.idle)),
          ],
        ),
      );
      final container = ProviderScope.containerOf(tester.element(find.byType(MaterialApp)));
      SharedPreferences.resetStatic();
      store.unavailable = true;
      await container.read(hostsProvider.notifier).ready;
      expect(container.read(hostsProvider).loaded, isFalse);
      store.unavailable = false;
      page.value = switch (entry) {
        'native shortcut' => const SystemEntryHost(),
        'web shortcut' => const WebEntryHost(),
        _ => const RemoteScreen(),
      };
      await pumpFrames(tester);
      if (entry != 'host list') {
        await tester.binding.defaultBinaryMessenger.handlePlatformMessage(
          'dsh/shortcuts',
          const StandardMethodCodec().encodeMethodCall(
            MethodCall('entry', {'kind': 'chat', 'host': HostRef.ssh(_host.id).encode(), 'sessionId': 'chat-a'}),
          ),
          (_) {},
        );
        await pumpFrames(tester);
        expect(container.read(activeHostProvider), HostRef.ssh(_host.id));
        expect(container.read(currentSessionProvider), 'chat-a');
      }
      expect(container.read(hostsProvider).sshById(_host.id)?.name, _host.name);
      await tester.pumpWidget(const SizedBox());
      await tester.pump(const Duration(milliseconds: 500));
    });
  }
}
