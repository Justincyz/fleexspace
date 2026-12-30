import 'dart:convert';
import 'dart:io';

import 'package:fleex_pda/src/api_client.dart';
import 'package:fleex_pda/src/device_store.dart';
import 'package:fleex_pda/src/job_flow.dart';
import 'package:fleex_pda/src/models.dart';
import 'package:fleex_pda/src/offline_queue.dart';
import 'package:fleex_pda/src/task_package.dart';
import 'package:fleex_pda/src/vendor_profiles.dart';
import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';

void main() {
  group('四厂商广播适配层', () {
    test('优博讯/新大陆/Zebra/Honeywell 各自 action+extra 解析为统一 ScanEvent', () {
      final cases = <(String, Map<String, Object?>, String)>[
        (
          'android.intent.action.SCANRESULT',
          {'SCAN_BARCODE': 'TRK-001'},
          'UROVO',
        ),
        (
          'nlscan.action.SCANNER_RESULT',
          {'SCAN_BARCODE1': 'SKU-002', 'SCAN_BARCODE_TYPE': 'CODE128'},
          'NEWLAND',
        ),
        (
          'com.fleexspace.pda.SCAN',
          {
            'com.symbol.datawedge.data_string': 'LOC-A01',
            'com.symbol.datawedge.label_type': 'LABEL-TYPE-CODE128',
          },
          'ZEBRA',
        ),
        (
          'com.fleexspace.pda.HONEYWELL',
          {'data': 'IB001-C03', 'codeId': 'j'},
          'HONEYWELL',
        ),
      ];
      for (final (action, extras, vendor) in cases) {
        final e = VendorProfiles.parseBroadcast(action, extras);
        expect(e, isNotNull, reason: vendor);
        expect(e!.source, vendor);
        expect(e.barcode, isNotEmpty);
      }
    });

    test('未知 action / 空码回 null，不臆造', () {
      expect(VendorProfiles.parseBroadcast('com.unknown', {'x': '1'}), isNull);
      expect(
        VendorProfiles.parseBroadcast('android.intent.action.SCANRESULT', {
          'SCAN_BARCODE': '  ',
        }),
        isNull,
      );
    });
  });

  group('三态回执与动作', () {
    test('回执三态解析 + duplicate 标记', () {
      final r = ActionReceipt.fromJson({
        'result': 'NEEDS_CONFIRM',
        'message': '数量不符',
        'duplicate': true,
      });
      expect(r.result, ReceiptResult.needsConfirm);
      expect(r.duplicate, isTrue);
    });

    test('五作业映射正式契约动作枚举；复核不可离线、收货可离线', () {
      expect(JobType.arrival.action, 'ARRIVAL_SCAN');
      expect(JobType.receiving.action, 'RECEIVE_BOX');
      expect(JobType.putaway.action, 'PUTAWAY_LINE');
      expect(JobType.picking.action, 'PICK_CONFIRM');
      expect(JobType.review.action, 'REVIEW_SCAN');
      expect(JobType.review.offlineQueueable, isFalse);
      expect(JobType.receiving.offlineQueueable, isTrue);
    });
  });

  group('离线队列', () {
    test('入队去重（同 clientActionId）、补传逐条出清、拒绝保留明示', () async {
      final q = OfflineQueue(InMemoryQueueStore());
      final a = ScanActionRequest(
        clientActionId: 'a1',
        action: 'RECEIVE_BOX',
        barcode: 'B1',
      );
      await q.enqueue(a);
      await q.enqueue(a);
      expect(await q.pendingCount, 1);
      final outcome = await q.flush(
        (actions) async => [
          const ActionReceipt(
            clientActionId: 'a1',
            result: ReceiptResult.rejected,
            message: '单据已关闭',
          ),
        ],
      );
      expect(outcome.rejected, 1);
      expect(await q.pendingCount, 0);
      expect((await q.rejected()).single.message, '单据已关闭');
    });
  });

  group('API 客户端（正式契约 WMS v1.0.27 + WMS 登录）', () {
    test('登录解信封拿令牌；扫码动作带双因子头与幂等键', () async {
      final seen = <http.Request>[];
      final client = PdaApiClient(
        baseUrl: 'http://localhost:8080',
        tenantId: 'FLEEXDEV',
        httpClient: MockClient((req) async {
          seen.add(req);
          if (req.url.path.endsWith('/auth/login')) {
            return http.Response(
              jsonEncode({
                'code': 'OK',
                'message': 'ok',
                'data': {
                  'token': 't1',
                  'expiresAt': '2026-12-21T00:00:00Z',
                  'account': 'wms01',
                  'end': 'wms',
                },
              }),
              200,
            );
          }
          return http.Response(
            jsonEncode({
              'code': 'OK',
              'message': 'ok',
              'data': {
                'result': 'ACCEPTED',
                'message': '已收货',
                'duplicate': false,
              },
            }),
            200,
          );
        }),
      );
      final session = await client.login('wms01', 'secret');
      expect(session.token, 't1');
      client.restoreBinding(
        deviceId: 7,
        warehouseId: 3,
        credential: 'dev-cred',
      );
      final receipt = await client.submitAction(
        const ScanActionRequest(
          clientActionId: 'x1',
          action: 'RECEIVE_BOX',
          barcode: 'B1',
          qty: 3,
        ),
      );
      expect(receipt.result, ReceiptResult.accepted);
      final actionReq = seen.last;
      expect(actionReq.headers['Authorization'], 'Bearer t1');
      // 正式契约双因子头（后端 PdaController），脚手架单头口径已修正
      expect(actionReq.headers['X-Pda-Device-Id'], '7');
      expect(actionReq.headers['X-Pda-Device-Credential'], 'dev-cred');
      expect(actionReq.headers.containsKey('X-Device-Credential'), isFalse);
      expect(jsonDecode(actionReq.body)['clientActionId'], 'x1');
    });

    test('后端错误码透传不吞', () async {
      final client = PdaApiClient(
        baseUrl: 'http://localhost:8080',
        tenantId: 'FLEEXDEV',
        httpClient: MockClient(
          (_) async => http.Response(
            jsonEncode({
              'code': 'AUTH_FAILED',
              'message': '账号或密码错误',
              'data': null,
            }),
            401,
          ),
        ),
      );
      expect(
        () => client.login('a', 'b'),
        throwsA(
          isA<PdaApiException>().having((e) => e.code, 'code', 'AUTH_FAILED'),
        ),
      );
    });
  });

  group('绑定令牌解析与绑定持久化', () {
    test('明文/JSON/URL 三形态解析，乱码回 null 不臆造', () {
      const token = 'AbC123_-xYzAbC123_-xYzAbC123_-xYzAbC123_-x';
      expect(parseBindToken(token), token);
      expect(parseBindToken('{"bindToken":"$token"}'), token);
      expect(parseBindToken('https://x.example/bind?bindToken=$token'), token);
      expect(parseBindToken('不是令牌!!'), isNull);
      expect(parseBindToken(''), isNull);
      expect(parseBindToken('{"other":1}'), isNull);
    });

    test('绑定落安全存储读回一致；损坏 JSON 清除回 null', () async {
      final repo = BindingRepository(InMemorySecureStore());
      const b = DeviceBinding(
        deviceId: 7,
        warehouseId: 3,
        credential: 'cred',
        serial: 'S1',
        vendor: 'UROVO',
        model: 'DT50',
        server: 'http://h:8080',
        tenantId: 'FLEEXDEV',
      );
      await repo.save(b);
      final loaded = await repo.load();
      expect(loaded?.deviceId, 7);
      expect(loaded?.credential, 'cred');
      expect(loaded?.warehouseId, 3);
      final store = InMemorySecureStore();
      await store.write('device_binding', '{broken');
      expect(await BindingRepository(store).load(), isNull);
      expect(await store.read('device_binding'), isNull);
    });

    test('厂商名映射契约枚举，认不出归 PHONE', () {
      expect(DeviceInfo.vendorFromManufacturer('UROVO'), 'UROVO');
      expect(DeviceInfo.vendorFromManufacturer('Newland'), 'NEWLAND');
      expect(DeviceInfo.vendorFromManufacturer('Zebra Technologies'), 'ZEBRA');
      expect(DeviceInfo.vendorFromManufacturer('Honeywell'), 'HONEYWELL');
      expect(DeviceInfo.vendorFromManufacturer('Xiaomi'), 'PHONE');
    });
  });

  group('文件离线队列', () {
    test('落盘读回、原子写无 tmp 残留、损坏文件隔离改名不静默清零', () async {
      final dir = await Directory.systemTemp.createTemp('pda_queue_test');
      addTearDown(() => dir.delete(recursive: true));
      final store = FileQueueStore(dir.path);
      final q = OfflineQueue(store);
      await q.enqueue(
        const ScanActionRequest(
          clientActionId: 'f1',
          action: 'RECEIVE_BOX',
          barcode: 'B1',
          qty: 2,
        ),
      );
      // 新实例读回（杀进程恢复等价）
      expect(await OfflineQueue(FileQueueStore(dir.path)).pendingCount, 1);
      expect(dir.listSync().any((e) => e.path.endsWith('.tmp')), isFalse);
      await File('${dir.path}/pda_pending.json').writeAsString('{broken');
      expect(await store.loadPending(), isEmpty);
      expect(
        dir.listSync().any((e) => e.path.contains('.bad-')),
        isTrue,
        reason: '损坏队列隔离留痕',
      );
    });

    test('补传分批 ≤200', () async {
      final q = OfflineQueue(InMemoryQueueStore());
      for (var i = 0; i < 250; i++) {
        await q.enqueue(
          ScanActionRequest(
            clientActionId: 'c$i',
            action: 'RECEIVE_BOX',
            barcode: 'B$i',
          ),
        );
      }
      final batchSizes = <int>[];
      final outcome = await q.flush((actions) async {
        batchSizes.add(actions.length);
        return [
          for (final a in actions)
            ActionReceipt(
              clientActionId: a.clientActionId,
              result: ReceiptResult.accepted,
            ),
        ];
      });
      expect(batchSizes, [200, 50]);
      expect(outcome.accepted, 250);
      expect(await q.pendingCount, 0);
    });
  });

  group('作业页状态机（数量/库位二次扫/复核计数）', () {
    test('上架：主码→等库位→扫错码不推进→库位码后可提交带 locationBarcode', () {
      final f = JobFlow(JobType.putaway);
      expect(f.canSubmit, isFalse);
      f.onScan('SKU-1', resolvedCodeType: 'SKU');
      expect(f.phase, JobPhase.awaitingLocation);
      expect(f.canSubmit, isFalse);
      final hint = f.onScan('SKU-2', resolvedCodeType: 'SKU');
      expect(hint, contains('库位'));
      expect(f.phase, JobPhase.awaitingLocation);
      f.onScan('LOC-A01', resolvedCodeType: 'LOCATION');
      f.setQty(5);
      final a = f.buildAction(clientActionId: 'p1');
      expect(a?.locationBarcode, 'LOC-A01');
      expect(a?.qty, 5);
      expect(a?.action, 'PUTAWAY_LINE');
    });

    test('收货数量 ≤0 不可提交；到仓无数量；复核逐件计数带 qty', () {
      final r = JobFlow(JobType.receiving);
      r.onScan('BOX-1');
      r.setQty(0);
      expect(r.buildAction(clientActionId: 'r1'), isNull);
      r.setQty(3);
      expect(r.buildAction(clientActionId: 'r1')?.qty, 3);

      final arrival = JobFlow(JobType.arrival);
      arrival.onScan('TRK-1');
      expect(arrival.buildAction(clientActionId: 'a1')?.qty, isNull);

      final review = JobFlow(JobType.review);
      review.onScan('SKU-1');
      review.onScan('SKU-1');
      review.onScan('SKU-2');
      expect(review.reviewCount, 3);
      expect(review.buildAction(clientActionId: 'v1')?.qty, 3);
      review.reset();
      expect(review.reviewCount, 0);
      expect(review.canSubmit, isFalse);
    });
  });

  group('任务包预下载与回放退避（2026-12-30）', () {
    test('任务包落盘读回、换仓不串用、过期判定、损坏隔离', () async {
      final dir = await Directory.systemTemp.createTemp('pda_pkg');
      addTearDown(() => dir.delete(recursive: true));
      final store = FileTaskPackageStore(dir.path);
      final pkg = TaskPackage(
        warehouseId: 7,
        fetchedAt: DateTime.utc(2026, 12, 30, 8),
        tasks: const [
          PdaTask(
            taskType: 'PICKING',
            refType: 'WAVE',
            refId: 11,
            docNo: 'W001',
            summary: '波次 W001',
          ),
        ],
      );
      await store.save(pkg);
      final loaded = await store.load(warehouseId: 7);
      expect(loaded?.tasks.single.docNo, 'W001');
      expect(await store.load(warehouseId: 8), isNull);
      expect(pkg.isStale(DateTime.utc(2026, 12, 30, 11)), isFalse);
      expect(pkg.isStale(DateTime.utc(2026, 12, 30, 13)), isTrue);

      await File('${dir.path}/pda_task_package.json').writeAsString('not json');
      expect(await store.load(warehouseId: 7), isNull);
      final bad = dir
          .listSync()
          .where((e) => e.path.contains('.bad-'))
          .toList();
      expect(bad, hasLength(1));
    });

    test('退避间隔指数增长封顶；补传失败重试后成功、拒绝不重试', () async {
      const policy = ReplayPolicy();
      expect(policy.delayFor(0), const Duration(seconds: 5));
      expect(policy.delayFor(1), const Duration(seconds: 10));
      expect(policy.delayFor(10), const Duration(minutes: 5));

      final queue = OfflineQueue(InMemoryQueueStore());
      await queue.enqueue(
        const ScanActionRequest(
          clientActionId: 'q1',
          action: 'RECEIVE_BOX',
          barcode: 'BOX-1',
        ),
      );
      var calls = 0;
      final sleeps = <Duration>[];
      final outcome = await queue.flushWithRetry((batch) async {
        calls++;
        if (calls < 3) throw StateError('offline');
        return [
          const ActionReceipt(
            clientActionId: 'q1',
            result: ReceiptResult.accepted,
          ),
        ];
      }, sleeper: (d) async => sleeps.add(d));
      expect(outcome.accepted, 1);
      expect(calls, 3);
      expect(sleeps, [const Duration(seconds: 5), const Duration(seconds: 10)]);
      expect(await queue.pendingCount, 0);

      // 业务拒绝是判定不是网络失败：一次调用即落拒绝清单，不重试。
      await queue.enqueue(
        const ScanActionRequest(
          clientActionId: 'q2',
          action: 'PUTAWAY_LINE',
          barcode: 'SKU-1',
        ),
      );
      var rejectCalls = 0;
      final rejected = await queue.flushWithRetry((batch) async {
        rejectCalls++;
        return [
          const ActionReceipt(
            clientActionId: 'q2',
            result: ReceiptResult.rejected,
            message: '库位已满',
          ),
        ];
      }, sleeper: (d) async {});
      expect(rejected.rejected, 1);
      expect(rejectCalls, 1);
      expect((await queue.rejected()).single.message, '库位已满');
    });

    test('补传重试耗尽抛错且队列保留不丢动作', () async {
      final queue = OfflineQueue(InMemoryQueueStore());
      await queue.enqueue(
        const ScanActionRequest(
          clientActionId: 'q3',
          action: 'PICK_CONFIRM',
          barcode: 'SKU-9',
        ),
      );
      await expectLater(
        queue.flushWithRetry(
          (batch) async => throw StateError('offline'),
          maxAttempts: 2,
          sleeper: (d) async {},
        ),
        throwsStateError,
      );
      expect(await queue.pendingCount, 1);
    });
  });
}
