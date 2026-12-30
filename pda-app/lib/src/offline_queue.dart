import 'dart:convert';
import 'dart:io';

import 'models.dart';

/// 离线队列存储面。真机用文件实现；测试用内存实现。
abstract interface class QueueStore {
  Future<List<ScanActionRequest>> loadPending();
  Future<void> savePending(List<ScanActionRequest> items);
  Future<List<ActionReceipt>> loadRejected();
  Future<void> saveRejected(List<ActionReceipt> items);
}

class InMemoryQueueStore implements QueueStore {
  List<ScanActionRequest> _pending = [];
  List<ActionReceipt> _rejected = [];

  @override
  Future<List<ScanActionRequest>> loadPending() async => List.of(_pending);
  @override
  Future<void> savePending(List<ScanActionRequest> items) async =>
      _pending = List.of(items);
  @override
  Future<List<ActionReceipt>> loadRejected() async => List.of(_rejected);
  @override
  Future<void> saveRejected(List<ActionReceipt> items) async =>
      _rejected = List.of(items);
}

/// 文件队列（应用文档目录下 JSON）。脚手架期不引 Room/sqflite，
/// 队列量级（单班次千条内）JSON 文件足够；量大再换本地库，接口不变。
class FileQueueStore implements QueueStore {
  FileQueueStore(this.dirPath);
  final String dirPath;

  File get _pendingFile => File('$dirPath/pda_pending.json');
  File get _rejectedFile => File('$dirPath/pda_rejected.json');

  Future<List<dynamic>> _read(File f) async {
    if (!await f.exists()) return const [];
    try {
      final decoded = jsonDecode(await f.readAsString());
      if (decoded is List) return decoded;
      throw const FormatException('queue file is not a list');
    } catch (_) {
      // 损坏队列不静默清零（会丢未补传动作）：隔离改名留痕，人工可查（异常必有落点）。
      try {
        await f.rename(
          '${f.path}.bad-${DateTime.now().millisecondsSinceEpoch}',
        );
      } catch (_) {}
      return const [];
    }
  }

  /// 原子写：先写临时文件再改名，杀进程/断电不留半截 JSON。
  Future<void> _writeAtomic(File f, String content) async {
    await Directory(dirPath).create(recursive: true);
    final tmp = File('${f.path}.tmp');
    await tmp.writeAsString(content, flush: true);
    await tmp.rename(f.path);
  }

  @override
  Future<List<ScanActionRequest>> loadPending() async =>
      (await _read(_pendingFile))
          .map(
            (e) =>
                ScanActionRequest.fromJson((e as Map).cast<String, dynamic>()),
          )
          .toList();

  @override
  Future<void> savePending(List<ScanActionRequest> items) => _writeAtomic(
    _pendingFile,
    jsonEncode(items.map((e) => e.toJson()).toList()),
  );

  @override
  Future<List<ActionReceipt>> loadRejected() async =>
      (await _read(_rejectedFile))
          .map(
            (e) => ActionReceipt.fromJson((e as Map).cast<String, dynamic>()),
          )
          .toList();

  @override
  Future<void> saveRejected(List<ActionReceipt> items) => _writeAtomic(
    _rejectedFile,
    jsonEncode([
      for (final r in items)
        {
          'clientActionId': r.clientActionId,
          'result': r.result.wire,
          'message': r.message,
          'duplicate': r.duplicate,
        },
    ]),
  );
}

/// 回放退避策略（弱网请求合并口径）：补传失败不紧循环打服务器，
/// 间隔指数增长封顶；封顶后保持低频重试，动作不丢（队列落盘）。
class ReplayPolicy {
  const ReplayPolicy({
    this.base = const Duration(seconds: 5),
    this.cap = const Duration(minutes: 5),
  });
  final Duration base;
  final Duration cap;

  /// 第 [attempt] 次失败后的等待（attempt 从 0 起）：5s→10s→20s…封顶 5min。
  Duration delayFor(int attempt) {
    var ms = base.inMilliseconds << attempt.clamp(0, 20);
    if (ms > cap.inMilliseconds) ms = cap.inMilliseconds;
    return Duration(milliseconds: ms);
  }
}

class FlushOutcome {
  const FlushOutcome({
    required this.accepted,
    required this.rejected,
    required this.needsConfirm,
  });
  final int accepted;
  final int rejected;
  final int needsConfirm;
}

/// 离线队列（设计 §6）：可离线动作排队补传，逐条回执；
/// 拒绝不静默丢弃——落拒绝清单端上明示，人工出清（异常必有落点）。
class OfflineQueue {
  OfflineQueue(this.store);
  final QueueStore store;

  Future<int> get pendingCount async => (await store.loadPending()).length;
  Future<List<ActionReceipt>> rejected() => store.loadRejected();

  /// 入队按 clientActionId 去重（双击/重扫不重复排队）。
  Future<void> enqueue(ScanActionRequest action) async {
    final items = await store.loadPending();
    if (items.any((e) => e.clientActionId == action.clientActionId)) return;
    items.add(action);
    await store.savePending(items);
  }

  /// 批量补传（契约 sync/batch 单批 ≤200，队列内部分批）。
  /// 回执覆盖到的条目出队；REJECTED 进拒绝清单；NEEDS_CONFIRM 留队待人工确认后重发。
  Future<FlushOutcome> flush(
    Future<List<ActionReceipt>> Function(List<ScanActionRequest>) sendBatch,
  ) async {
    final items = await store.loadPending();
    if (items.isEmpty)
      return const FlushOutcome(accepted: 0, rejected: 0, needsConfirm: 0);
    final receipts = <ActionReceipt>[];
    for (var i = 0; i < items.length; i += 200) {
      final end = i + 200 > items.length ? items.length : i + 200;
      receipts.addAll(await sendBatch(items.sublist(i, end)));
    }
    final byId = {for (final r in receipts) r.clientActionId: r};
    var accepted = 0, rejected = 0, needsConfirm = 0;
    final remain = <ScanActionRequest>[];
    final rejectedList = await store.loadRejected();
    for (final item in items) {
      final r = byId[item.clientActionId];
      if (r == null) {
        remain.add(item);
        continue;
      }
      switch (r.result) {
        case ReceiptResult.accepted:
          accepted++;
        case ReceiptResult.rejected:
          rejected++;
          rejectedList.add(r);
        case ReceiptResult.needsConfirm:
          needsConfirm++;
          remain.add(item);
      }
    }
    await store.savePending(remain);
    await store.saveRejected(rejectedList);
    return FlushOutcome(
      accepted: accepted,
      rejected: rejected,
      needsConfirm: needsConfirm,
    );
  }

  /// 带退避的补传：发送抛错（断网/超时）按 [ReplayPolicy] 等待后重试，
  /// 最多 [maxAttempts] 次；仍失败抛回最后异常，队列原样保留不丢动作。
  /// [sleeper] 可注入以便测试不真等。回执冲突（REJECTED）不重试——
  /// 那是业务判定，落拒绝清单人工出清（异常必有落点）。
  Future<FlushOutcome> flushWithRetry(
    Future<List<ActionReceipt>> Function(List<ScanActionRequest>) sendBatch, {
    int maxAttempts = 4,
    ReplayPolicy policy = const ReplayPolicy(),
    Future<void> Function(Duration)? sleeper,
  }) async {
    final sleep = sleeper ?? (d) => Future<void>.delayed(d);
    Object? lastError;
    for (var attempt = 0; attempt < maxAttempts; attempt++) {
      try {
        return await flush(sendBatch);
      } catch (e) {
        lastError = e;
        if (attempt + 1 < maxAttempts) await sleep(policy.delayFor(attempt));
      }
    }
    throw lastError ?? StateError('flushWithRetry: no attempt ran');
  }
}
