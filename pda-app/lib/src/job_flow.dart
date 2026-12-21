import 'models.dart';

/// 作业页深化状态机（纯 Dart 可测，页面只呈现）。
///
/// 一期五作业的端上流程差异：
/// - 到仓 ARRIVAL_SCAN：扫跟踪号即提交，无数量。
/// - 收货 RECEIVE_BOX / 拣货 PICK_CONFIRM：扫码 + 数量（>0 才可提交）。
/// - 上架 PUTAWAY_LINE：扫产品/箱码 + 数量 + **库位码二次扫**（locationBarcode），
///   库位未扫不许提交——上错库位是库存孤儿的源头（异常必有落点）。
/// - 打包复核 REVIEW_SCAN：逐件扫码计数，计数随每扫累加，提交带 qty=已扫件数，
///   必须在线（offlineQueueable=false 既有口径）。
enum JobPhase {
  /// 等主码（跟踪号/箱码/产品码）。
  awaitingPrimary,

  /// 上架专用：主码已扫，等库位码二次扫。
  awaitingLocation,

  /// 可提交。
  ready,
}

class JobFlow {
  JobFlow(this.job);

  final JobType job;
  JobPhase phase = JobPhase.awaitingPrimary;
  String? primaryBarcode;
  String? locationBarcode;
  int qty = 1;

  /// 复核逐件计数（其余作业不用）。
  int reviewCount = 0;

  bool get needsQty =>
      job == JobType.receiving ||
      job == JobType.putaway ||
      job == JobType.picking;

  bool get needsLocation => job == JobType.putaway;

  bool get canSubmit {
    if (primaryBarcode == null) return false;
    if (needsQty && qty <= 0) return false;
    if (needsLocation && (locationBarcode == null || locationBarcode!.isEmpty))
      return false;
    return phase == JobPhase.ready;
  }

  /// 扫到一码推进状态。回提示文案（页面呈现），null=无特殊提示。
  /// [resolvedCodeType] 为 resolve 回的 codeType（可空=未解析/离线）：
  /// 上架等库位时扫到非 LOCATION 码明示扫错，不推进。
  String? onScan(String barcode, {String? resolvedCodeType}) {
    final code = barcode.trim();
    if (code.isEmpty) return '空码忽略';
    if (job == JobType.review) {
      primaryBarcode = code;
      reviewCount++;
      phase = JobPhase.ready;
      return '复核已扫 $reviewCount 件';
    }
    if (phase == JobPhase.awaitingLocation) {
      if (resolvedCodeType != null &&
          resolvedCodeType != 'LOCATION' &&
          resolvedCodeType != 'UNKNOWN') {
        return '请扫库位码（刚扫的是 $resolvedCodeType）';
      }
      locationBarcode = code;
      phase = JobPhase.ready;
      return '库位 $code 已确认，可提交上架';
    }
    primaryBarcode = code;
    if (needsLocation) {
      phase = JobPhase.awaitingLocation;
      return '已扫主码，请再扫目标库位码';
    }
    phase = JobPhase.ready;
    return null;
  }

  void setQty(int value) => qty = value;

  /// 组提交动作；不可提交时回 null（页面禁用按钮同口径，不臆造默认值）。
  ScanActionRequest? buildAction({
    required String clientActionId,
    int? refId,
    DateTime? scannedAt,
  }) {
    if (!canSubmit) return null;
    return ScanActionRequest(
      clientActionId: clientActionId,
      action: job.action,
      barcode: primaryBarcode!,
      refId: refId,
      qty: job == JobType.review ? reviewCount : (needsQty ? qty : null),
      locationBarcode: needsLocation ? locationBarcode : null,
      scannedAt: scannedAt,
    );
  }

  /// 提交成功后复位迎下一件；复核计数清零。
  void reset() {
    phase = JobPhase.awaitingPrimary;
    primaryBarcode = null;
    locationBarcode = null;
    qty = 1;
    reviewCount = 0;
  }
}
