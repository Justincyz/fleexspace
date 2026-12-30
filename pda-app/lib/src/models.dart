/// PDA 扫描端核心模型。对齐 开发文档/PDA联动设计-20261220.md 与
/// contracts/wms.openapi.yaml v1.0.27（正式契约）。
library;

/// 统一扫码事件：四厂商广播/摄像头/手工录入全部收口到此形状。
class ScanEvent {
  const ScanEvent({
    required this.barcode,
    this.symbology,
    required this.source,
    required this.scannedAt,
  });

  final String barcode;
  final String? symbology;

  /// UROVO / NEWLAND / ZEBRA / HONEYWELL / CAMERA / MANUAL
  final String source;
  final DateTime scannedAt;
}

/// 一期五作业（设计 §8）。动作枚举与正式契约 scan/actions 一致。
enum JobType {
  arrival('到仓', 'ARRIVAL_SCAN', 'ARRIVAL', true),
  receiving('收货', 'RECEIVE_BOX', 'RECEIVING', true),
  putaway('上架', 'PUTAWAY_LINE', 'PUTAWAY', true),
  picking('拣货', 'PICK_CONFIRM', 'PICKING', true),
  review('打包复核', 'REVIEW_SCAN', 'REVIEW', false);

  const JobType(this.label, this.action, this.context, this.offlineQueueable);

  final String label;

  /// 正式契约 scan/actions 动作枚举。
  final String action;

  /// scan/resolve 作业上下文。
  final String context;

  /// 设计 §6 离线分级：复核完成涉及库存扣减与计费时点，必须在线；
  /// 其余动作自包含可排队补传。
  final bool offlineQueueable;
}

/// 后端回执三态（设计 §4：每扫必有回执）。
enum ReceiptResult {
  accepted('ACCEPTED'),
  rejected('REJECTED'),
  needsConfirm('NEEDS_CONFIRM');

  const ReceiptResult(this.wire);
  final String wire;

  static ReceiptResult fromWire(String? v) => values.firstWhere(
    (e) => e.wire == v,
    orElse: () => ReceiptResult.rejected,
  );
}

class ActionReceipt {
  const ActionReceipt({
    this.clientActionId,
    required this.result,
    this.message,
    this.duplicate = false,
  });

  final String? clientActionId;
  final ReceiptResult result;
  final String? message;

  /// 幂等命中回原回执（同 clientActionId 重发）。
  final bool duplicate;

  factory ActionReceipt.fromJson(Map<String, dynamic> j) => ActionReceipt(
    clientActionId: j['clientActionId'] as String?,
    result: ReceiptResult.fromWire(j['result'] as String?),
    message: j['message'] as String?,
    duplicate: j['duplicate'] == true,
  );
}

/// 扫码动作提交（正式契约 scan/actions / sync/batch 同形）。
class ScanActionRequest {
  const ScanActionRequest({
    required this.clientActionId,
    required this.action,
    required this.barcode,
    this.refId,
    this.qty,
    this.locationBarcode,
    this.scannedAt,
  });

  /// 端上 UUID，(deviceId, clientActionId) 去重——重发/补传不重复落单。
  final String clientActionId;
  final String action;
  final String barcode;
  final int? refId;
  final int? qty;
  final String? locationBarcode;
  final DateTime? scannedAt;

  Map<String, dynamic> toJson() => {
    'clientActionId': clientActionId,
    'action': action,
    'barcode': barcode,
    if (refId != null) 'refId': refId,
    if (qty != null) 'qty': qty,
    if (locationBarcode != null) 'locationBarcode': locationBarcode,
    if (scannedAt != null) 'scannedAt': scannedAt!.toIso8601String(),
  };

  factory ScanActionRequest.fromJson(Map<String, dynamic> j) =>
      ScanActionRequest(
        clientActionId: j['clientActionId'] as String,
        action: j['action'] as String,
        barcode: j['barcode'] as String,
        refId: (j['refId'] as num?)?.toInt(),
        qty: (j['qty'] as num?)?.toInt(),
        locationBarcode: j['locationBarcode'] as String?,
        scannedAt: j['scannedAt'] == null
            ? null
            : DateTime.tryParse(j['scannedAt'] as String),
      );
}

/// 条码解析结果（正式契约 scan/resolve）。
class ResolveResult {
  const ResolveResult({
    required this.codeType,
    required this.found,
    this.summary,
    this.refType,
    this.refId,
    this.availableActions = const [],
    this.hint,
  });

  final String codeType;
  final bool found;
  final String? summary;
  final String? refType;
  final int? refId;
  final List<String> availableActions;

  /// 扫错码/未匹配明示文案（不让错误进单据）。
  final String? hint;

  factory ResolveResult.fromJson(Map<String, dynamic> j) => ResolveResult(
    codeType: j['codeType'] as String? ?? 'UNKNOWN',
    found: j['found'] == true,
    summary: j['summary'] as String?,
    refType: j['refType'] as String?,
    refId: (j['refId'] as num?)?.toInt(),
    availableActions: (j['availableActions'] as List? ?? const [])
        .map((e) => '$e')
        .toList(),
    hint: j['hint'] as String?,
  );
}

/// 待办任务（正式契约 tasks/next）。
class PdaTask {
  const PdaTask({
    required this.taskType,
    this.refType,
    this.refId,
    this.docNo,
    this.summary,
  });

  final String taskType;
  final String? refType;
  final int? refId;
  final String? docNo;
  final String? summary;

  factory PdaTask.fromJson(Map<String, dynamic> j) => PdaTask(
    taskType: j['taskType'] as String? ?? '',
    refType: j['refType'] as String?,
    refId: (j['refId'] as num?)?.toInt(),
    docNo: j['docNo'] as String?,
    summary: j['summary'] as String?,
  );

  Map<String, dynamic> toJson() => {
    'taskType': taskType,
    if (refType != null) 'refType': refType,
    if (refId != null) 'refId': refId,
    if (docNo != null) 'docNo': docNo,
    if (summary != null) 'summary': summary,
  };
}

/// WMS 员工登录会话（POST /api/wms/auth/login，与桌面 WMS 同账号体系）。
class WmsSession {
  const WmsSession({
    required this.token,
    this.expiresAt,
    required this.account,
  });

  final String token;
  final String? expiresAt;
  final String account;

  factory WmsSession.fromJson(Map<String, dynamic> j) => WmsSession(
    token: j['token'] as String? ?? '',
    expiresAt: j['expiresAt'] as String?,
    account: j['account'] as String? ?? '',
  );
}
