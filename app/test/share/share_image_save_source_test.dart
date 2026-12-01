import 'dart:async';
import 'dart:convert';
import 'dart:io';
import 'dart:typed_data';

import 'package:dsh_app/state/artifacts.dart';
import 'package:dsh_app/ui/share/share_export.dart';
import 'package:flutter/services.dart' show PlatformException;
import 'package:flutter_test/flutter_test.dart';

final _red = base64Decode(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGM4IagMAAKhAP2TK+HoAAAAAElFTkSuQmCC',
);
final _blue = base64Decode(
  'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAIAAACQd1PeAAAADElEQVR4nGPQUvwKAAG5AUHqlekRAAAAAElFTkSuQmCC',
);

class _Album extends FilesChannel {
  _Album(this.consume);
  final Future<String> Function(File file) consume;

  @override
  Future<String> saveToDownloads(String path, {required String name, required String mime}) {
    expect(name, 'dsh-go-20261024-153012.png');
    expect(mime, 'image/png');
    return consume(File(path));
  }
}

// Follow the image page's save action starting with its captured bytes.
Future<String> _save(ShareExporter exporter, Uint8List png) async => exporter.save(await exporter.write(png));

void main() {
  late Directory cache;
  late DateTime now;

  setUp(() async {
    cache = await Directory.systemTemp.createTemp('share-image-save-');
    now = DateTime(2026, 10, 24, 15, 30, 12);
  });
  tearDown(() => cache.delete(recursive: true));

  ShareExporter exporter(Future<String> Function(File) consume) =>
      ShareExporter(files: _Album(consume), cacheRoot: () async => cache, clock: () => now);

  test('a single image save hands the album the captured PNG and returns its location', () async {
    final out = exporter((file) async {
      expect(await file.readAsBytes(), _red);
      return 'album/first.png';
    });
    expect(await _save(out, _red), 'album/first.png');
  });

  test('two saves within a second deliver their own pixels to delayed album readers', () async {
    final entered = Completer<File>();
    final release = Completer<void>();
    final first = _save(
      exporter((file) async {
        entered.complete(file);
        await release.future;
        expect(await file.readAsBytes(), _red);
        return 'album/first.png';
      }),
      _red,
    );
    final a = await entered.future;
    late File b;
    try {
      expect(
        await _save(
          exporter((file) async {
            b = file;
            expect(await file.readAsBytes(), _blue);
            return 'album/second.png';
          }),
          _blue,
        ),
        'album/second.png',
      );
      expect(await a.exists(), isTrue);
    } finally {
      release.complete();
      await first;
    }
    expect(a.path, isNot(b.path));
    expect(await a.parent.exists(), isFalse);
    expect(await b.parent.exists(), isFalse);
  });

  test('pruning the share cache keeps the source of a pending album save', () async {
    final entered = Completer<File>();
    final release = Completer<void>();
    final out = exporter((file) async {
      entered.complete(file);
      await release.future;
      expect(await file.readAsBytes(), _red);
      return 'album/first.png';
    });
    final saving = _save(out, _red);
    final source = await entered.future;
    try {
      // Keep the sort deterministic on filesystems with coarse timestamps.
      await source.setLastModified(DateTime(2000));
      for (var i = 0; i < 5; i++) {
        now = now.add(const Duration(seconds: 1));
        await out.write(_blue);
      }
    } finally {
      release.complete();
      await saving;
    }
    expect(await source.parent.exists(), isFalse);
  });

  for (final code in ['cancelled', 'permission']) {
    test('album $code preserves the native error and removes its temporary PNG', () async {
      final failure = PlatformException(code: code);
      late File source;
      final out = exporter((file) async {
        source = file;
        expect(await source.readAsBytes(), _red);
        throw failure;
      });
      await expectLater(_save(out, _red), throwsA(same(failure)));
      expect(await source.parent.exists(), isFalse);
    });
  }
}
