import 'models.dart';

/// 四厂商 PDA 广播适配层（设计 §2.1）。
///
/// 差异只在 action 名与 extra key，业务代码只见统一 [ScanEvent]。
/// 广播口径为公开文档调研值，实施时以到手设备固件真机复核（设计 §9 登记）：
/// 优博讯 extra key、Honeywell Data Intent 开启步骤须真机验证。
class VendorProfile {
  const VendorProfile({
    required this.vendor,
    required this.actions,
    required this.barcodeKeys,
    this.symbologyKeys = const [],
  });

  final String vendor;
  final List<String> actions;
  final List<String> barcodeKeys;
  final List<String> symbologyKeys;
}

abstract final class VendorProfiles {
  static const urovo = VendorProfile(
    vendor: 'UROVO',
    actions: ['android.intent.action.SCANRESULT'],
    barcodeKeys: ['SCAN_BARCODE', 'barcode_string', 'scannerdata'],
  );
  static const newland = VendorProfile(
    vendor: 'NEWLAND',
    actions: ['nlscan.action.SCANNER_RESULT'],
    barcodeKeys: ['SCAN_BARCODE1', 'SCAN_BARCODE'],
    symbologyKeys: ['SCAN_BARCODE_TYPE'],
  );

  /// Zebra DataWedge Intent 输出：action 由本 App 建 profile 时自定义
  /// （原生侧 MainActivity 编程建 profile，零手工配置，设计 §2.1）。
  static const zebra = VendorProfile(
    vendor: 'ZEBRA',
    actions: ['com.fleexspace.pda.SCAN'],
    barcodeKeys: ['com.symbol.datawedge.data_string'],
    symbologyKeys: ['com.symbol.datawedge.label_type'],
  );

  /// Honeywell Data Intent：action 自定义，须每台设备在 Honeywell Settings
  /// 一次性开启（App 无法自助配置，设计 §9 登记为实施成本）。
  static const honeywell = VendorProfile(
    vendor: 'HONEYWELL',
    actions: ['com.fleexspace.pda.HONEYWELL'],
    barcodeKeys: ['data'],
    symbologyKeys: ['codeId'],
  );

  static const all = [urovo, newland, zebra, honeywell];

  /// 全部广播 action（原生侧动态注册 Receiver 用；安卓 8+ 静态隐式广播受限）。
  static List<String> get allActions => [for (final p in all) ...p.actions];

  /// 广播解析：未知 action 或空码回 null，不臆造。
  static ScanEvent? parseBroadcast(
    String action,
    Map<String, Object?> extras, {
    DateTime? now,
  }) {
    for (final p in all) {
      if (!p.actions.contains(action)) continue;
      String? pick(List<String> keys) {
        for (final k in keys) {
          final v = extras[k];
          if (v is String && v.trim().isNotEmpty) return v.trim();
        }
        return null;
      }

      final barcode = pick(p.barcodeKeys);
      if (barcode == null) return null;
      return ScanEvent(
        barcode: barcode,
        symbology: pick(p.symbologyKeys),
        source: p.vendor,
        scannedAt: now ?? DateTime.now(),
      );
    }
    return null;
  }
}
