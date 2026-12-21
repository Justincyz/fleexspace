import 'dart:async';

import 'package:flutter/services.dart';

import 'models.dart';
import 'vendor_profiles.dart';

/// 扫码通道面（设计 §4）：硬件广播 / 摄像头 / 手工录入统一出 [ScanEvent]。
abstract interface class ScanChannel {
  Stream<ScanEvent> get events;
  void dispose();
}

/// PDA 硬件广播通道：原生侧（MainActivity）动态注册四厂商 action 的
/// BroadcastReceiver，经 EventChannel 把 {action, extras} 透传上来，
/// Dart 侧 [VendorProfiles] 适配层收口——厂商差异不进业务代码。
class BroadcastScanChannel implements ScanChannel {
  BroadcastScanChannel({
    EventChannel channel = const EventChannel('com.fleexspace.pda/scan_events'),
  }) : _stream = channel
           .receiveBroadcastStream()
           .map((raw) {
             final m = (raw as Map).cast<String, Object?>();
             final extras = ((m['extras'] as Map?) ?? const {})
                 .cast<String, Object?>();
             return VendorProfiles.parseBroadcast(
               m['action'] as String? ?? '',
               extras,
             );
           })
           .where((e) => e != null)
           .cast<ScanEvent>();

  final Stream<ScanEvent> _stream;

  @override
  Stream<ScanEvent> get events => _stream;

  @override
  void dispose() {}
}

/// 手工录入/模拟注入通道（兜底入口 + QA 广播注入的端上等价物）。
class ManualScanChannel implements ScanChannel {
  final _controller = StreamController<ScanEvent>.broadcast();

  void inject(String barcode, {String source = 'MANUAL'}) {
    final code = barcode.trim();
    if (code.isEmpty) return;
    _controller.add(
      ScanEvent(barcode: code, source: source, scannedAt: DateTime.now()),
    );
  }

  @override
  Stream<ScanEvent> get events => _controller.stream;

  @override
  void dispose() => _controller.close();
}

/// 双通道合并：硬件广播为主、手工/摄像头注入为辅，同一作业页只听一条流。
class MergedScanChannel implements ScanChannel {
  MergedScanChannel(this.channels);
  final List<ScanChannel> channels;

  @override
  Stream<ScanEvent> get events {
    late StreamController<ScanEvent> controller;
    final subs = <StreamSubscription<ScanEvent>>[];
    controller = StreamController<ScanEvent>.broadcast(
      onListen: () {
        for (final c in channels) {
          subs.add(
            c.events.listen(controller.add, onError: controller.addError),
          );
        }
      },
      onCancel: () async {
        for (final s in subs) {
          await s.cancel();
        }
        subs.clear();
      },
    );
    return controller.stream;
  }

  @override
  void dispose() {
    for (final c in channels) {
      c.dispose();
    }
  }
}
