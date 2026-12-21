import 'dart:convert';

import 'package:http/http.dart' as http;

import 'models.dart';

/// 后端错误透传（错误码+文案），页面层明示，不在此吞掉。
class PdaApiException implements Exception {
  const PdaApiException(this.code, this.message, this.statusCode);
  final String code;
  final String message;
  final int statusCode;
  @override
  String toString() => '[$code] $message';
}

/// PDA 扫码面 API 客户端。
///
/// 对接面：WMS 登录 + 扫码面 6 端点（正式契约 contracts/wms.openapi.yaml v1.0.27）。
/// 双因子：员工令牌 + 设备凭证头 X-Pda-Device-Id / X-Pda-Device-Credential
/// （后端 PdaController 口径；脚手架期误用单头已修正并单测钉住）。
/// 响应信封 {code,message,data} 与三端既有口径一致。
class PdaApiClient {
  PdaApiClient({
    required this.baseUrl,
    required this.tenantId,
    http.Client? httpClient,
  }) : _http = httpClient ?? http.Client();

  final String baseUrl;

  /// 登录端点作租户定位（X-Tenant-Id），令牌模式下业务端点由服务端覆写。
  final String tenantId;
  final http.Client _http;

  WmsSession? session;
  String? deviceCredential;
  int? deviceId;
  int? warehouseId;

  Map<String, String> _headers({bool auth = true}) => {
    'Content-Type': 'application/json',
    'X-Tenant-Id': tenantId,
    if (auth && session != null) 'Authorization': 'Bearer ${session!.token}',
    if (deviceId != null) 'X-Pda-Device-Id': '$deviceId',
    if (deviceCredential != null) 'X-Pda-Device-Credential': deviceCredential!,
  };

  Future<dynamic> _unwrap(http.Response res) async {
    Map<String, dynamic> body;
    try {
      body = (jsonDecode(utf8.decode(res.bodyBytes)) as Map)
          .cast<String, dynamic>();
    } catch (_) {
      throw PdaApiException(
        'BAD_RESPONSE',
        '服务端响应不可解析（HTTP ${res.statusCode}）',
        res.statusCode,
      );
    }
    final code = body['code'] as String? ?? '';
    if (res.statusCode >= 400 || (code.isNotEmpty && code != 'OK')) {
      throw PdaApiException(
        code.isEmpty ? 'HTTP_${res.statusCode}' : code,
        body['message'] as String? ?? '请求失败',
        res.statusCode,
      );
    }
    return body['data'];
  }

  Future<dynamic> _post(
    String path,
    Map<String, dynamic> payload, {
    bool auth = true,
  }) async {
    final res = await _http
        .post(
          Uri.parse('$baseUrl$path'),
          headers: _headers(auth: auth),
          body: jsonEncode(payload),
        )
        .timeout(const Duration(seconds: 10));
    return _unwrap(res);
  }

  /// WMS 员工登录（与桌面 WMS 同账号体系，令牌 12 小时）。
  Future<WmsSession> login(String account, String password) async {
    final data = await _post('/api/wms/auth/login', {
      'account': account,
      'password': password,
    }, auth: false);
    session = WmsSession.fromJson((data as Map).cast<String, dynamic>());
    return session!;
  }

  bool get isBound =>
      deviceId != null && warehouseId != null && deviceCredential != null;

  /// 重启恢复绑定（安全存储读回后注入，免重扫二维码）。
  void restoreBinding({
    required int deviceId,
    required int warehouseId,
    required String credential,
  }) {
    this.deviceId = deviceId;
    this.warehouseId = warehouseId;
    deviceCredential = credential;
  }

  void clearBinding() {
    deviceId = null;
    warehouseId = null;
    deviceCredential = null;
  }

  /// 设备注册（扫 OMP 绑定二维码的一次性令牌）。凭证仅此一次明示，
  /// 调用方须立即落安全存储（BindingRepository）。
  Future<void> registerDevice({
    required String bindToken,
    required String deviceSerial,
    required String vendor,
    required String model,
    required String appVersion,
  }) async {
    final data = await _post('/api/wms/pda/devices/register', {
      'bindToken': bindToken,
      'deviceSerial': deviceSerial,
      'vendor': vendor,
      'model': model,
      'appVersion': appVersion,
    });
    final j = (data as Map).cast<String, dynamic>();
    deviceId = (j['deviceId'] as num?)?.toInt();
    warehouseId = (j['warehouseId'] as num?)?.toInt();
    deviceCredential = j['deviceCredential'] as String?;
  }

  /// 心跳：回强制升级标记。
  Future<bool> heartbeat({
    required String appVersion,
    int? batteryPercent,
    int? pendingSyncCount,
  }) async {
    final data = await _post('/api/wms/pda/devices/heartbeat', {
      'appVersion': appVersion,
      if (batteryPercent != null) 'batteryPercent': batteryPercent,
      if (pendingSyncCount != null) 'pendingSyncCount': pendingSyncCount,
    });
    return (data as Map)['forceUpgrade'] == true;
  }

  /// 条码解析：扫任何码先解析再呈现，扫错码当场明示。
  Future<ResolveResult> resolve({
    required int warehouseId,
    required String barcode,
    String? symbology,
    String? context,
  }) async {
    final data = await _post('/api/wms/pda/scan/resolve', {
      'warehouseId': warehouseId,
      'barcode': barcode,
      if (symbology != null) 'symbology': symbology,
      if (context != null) 'context': context,
    });
    return ResolveResult.fromJson((data as Map).cast<String, dynamic>());
  }

  /// 扫码动作统一提交（clientActionId 幂等），回三态回执。
  Future<ActionReceipt> submitAction(ScanActionRequest action) async {
    final data = await _post('/api/wms/pda/scan/actions', action.toJson());
    final j = (data as Map).cast<String, dynamic>();
    return ActionReceipt.fromJson({
      ...j,
      'clientActionId': j['clientActionId'] ?? action.clientActionId,
    });
  }

  /// 离线批量补传，逐条回执与提交同序。
  Future<List<ActionReceipt>> syncBatch(List<ScanActionRequest> actions) async {
    final data = await _post('/api/wms/pda/sync/batch', {
      'actions': actions.map((e) => e.toJson()).toList(),
    });
    final receipts = ((data as Map)['receipts'] as List? ?? const []);
    return receipts
        .map((e) => ActionReceipt.fromJson((e as Map).cast<String, dynamic>()))
        .toList();
  }

  /// 本仓待办任务队列。
  Future<List<PdaTask>> nextTasks({
    required int warehouseId,
    int limit = 50,
  }) async {
    final res = await _http
        .get(
          Uri.parse(
            '$baseUrl/api/wms/pda/tasks/next?warehouseId=$warehouseId&limit=$limit',
          ),
          headers: _headers(),
        )
        .timeout(const Duration(seconds: 10));
    final data = await _unwrap(res);
    final tasks = ((data as Map)['tasks'] as List? ?? const []);
    return tasks
        .map((e) => PdaTask.fromJson((e as Map).cast<String, dynamic>()))
        .toList();
  }
}
