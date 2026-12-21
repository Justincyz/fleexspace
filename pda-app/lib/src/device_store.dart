import 'dart:convert';

/// 设备绑定信息（注册成功后落安全存储，重启恢复免重绑）。
/// deviceCredential 仅注册响应回一次明文，端上必须加密存储（契约 WMS v1.0.27）。
class DeviceBinding {
  const DeviceBinding({
    required this.deviceId,
    required this.warehouseId,
    required this.credential,
    required this.serial,
    required this.vendor,
    required this.model,
    required this.server,
    required this.tenantId,
  });

  final int deviceId;
  final int warehouseId;
  final String credential;
  final String serial;
  final String vendor;
  final String model;

  /// 注册时的服务器/租户——凭证只对该环境有效，换环境须重绑，明示不静默串用。
  final String server;
  final String tenantId;

  Map<String, dynamic> toJson() => {
    'deviceId': deviceId,
    'warehouseId': warehouseId,
    'credential': credential,
    'serial': serial,
    'vendor': vendor,
    'model': model,
    'server': server,
    'tenantId': tenantId,
  };

  static DeviceBinding? tryFromJson(Map<String, dynamic> j) {
    final deviceId = (j['deviceId'] as num?)?.toInt();
    final warehouseId = (j['warehouseId'] as num?)?.toInt();
    final credential = j['credential'] as String?;
    if (deviceId == null ||
        warehouseId == null ||
        credential == null ||
        credential.isEmpty) {
      return null;
    }
    return DeviceBinding(
      deviceId: deviceId,
      warehouseId: warehouseId,
      credential: credential,
      serial: j['serial'] as String? ?? '',
      vendor: j['vendor'] as String? ?? 'OTHER',
      model: j['model'] as String? ?? '',
      server: j['server'] as String? ?? '',
      tenantId: j['tenantId'] as String? ?? '',
    );
  }
}

/// 安全存储面。真机实现走原生 Keystore/Keychain（自写 channel，零第三方依赖）；
/// 测试用内存实现。存的是绑定 JSON 全文，原生侧加密后落盘。
abstract interface class SecureStore {
  Future<String?> read(String key);
  Future<void> write(String key, String value);
  Future<void> delete(String key);

  /// 应用私有目录（离线队列文件落点），杀进程不丢。
  Future<String> appDir();
}

class InMemorySecureStore implements SecureStore {
  InMemorySecureStore({this.dir = '/tmp'});
  final String dir;
  final Map<String, String> _map = {};

  @override
  Future<String?> read(String key) async => _map[key];
  @override
  Future<void> write(String key, String value) async => _map[key] = value;
  @override
  Future<void> delete(String key) async => _map.remove(key);
  @override
  Future<String> appDir() async => dir;
}

/// 设备信息（注册预填）：厂商/型号/序列号。安卓 10+ Build.SERIAL 受限，
/// 原生侧回退 ANDROID_ID 作稳定设备标识（同仓重注册轮换凭证口径不变）。
class DeviceInfo {
  const DeviceInfo({
    required this.serial,
    required this.vendor,
    required this.model,
  });

  final String serial;

  /// 契约枚举 UROVO/NEWLAND/ZEBRA/HONEYWELL/PHONE/OTHER。
  final String vendor;
  final String model;

  static const vendors = [
    'UROVO',
    'NEWLAND',
    'ZEBRA',
    'HONEYWELL',
    'PHONE',
    'OTHER',
  ];

  /// 厂商名（Build.MANUFACTURER）→ 契约枚举，认不出归 OTHER 不臆造。
  static String vendorFromManufacturer(String manufacturer) {
    final m = manufacturer.toUpperCase();
    if (m.contains('UROVO')) return 'UROVO';
    if (m.contains('NEWLAND') || m.contains('NLS')) return 'NEWLAND';
    if (m.contains('ZEBRA') || m.contains('SYMBOL') || m.contains('MOTOROLA'))
      return 'ZEBRA';
    if (m.contains('HONEYWELL')) return 'HONEYWELL';
    return 'PHONE';
  }
}

/// 解析 OMP 绑定二维码内容为一次性令牌。
/// 现行 OMP 设备管理页二维码载荷 = 令牌明文（43 字符 base64url）；
/// 防御兼容 JSON（{"bindToken":...}）与 URL query（?bindToken=/token=）形态，
/// 解析不出回 null 明示，不把整串乱码当令牌提交。
String? parseBindToken(String scanned) {
  final s = scanned.trim();
  if (s.isEmpty) return null;
  if (s.startsWith('{')) {
    try {
      final j = jsonDecode(s);
      if (j is Map) {
        final t = (j['bindToken'] ?? j['token']) as String?;
        if (t != null && t.trim().isNotEmpty) return t.trim();
      }
    } catch (_) {
      return null;
    }
    return null;
  }
  final uri = Uri.tryParse(s);
  if (uri != null && uri.hasScheme && uri.queryParameters.isNotEmpty) {
    final t = uri.queryParameters['bindToken'] ?? uri.queryParameters['token'];
    if (t != null && t.trim().isNotEmpty) return t.trim();
    return null;
  }
  // 明文令牌：base64url 字符集且长度合理（后端 32 字节随机 → 43 字符）。
  if (RegExp(r'^[A-Za-z0-9_-]{16,128}$').hasMatch(s)) return s;
  return null;
}

/// 绑定持久化收口：读写 DeviceBinding JSON 于安全存储。
class BindingRepository {
  BindingRepository(this.store);
  final SecureStore store;
  static const _key = 'device_binding';

  Future<DeviceBinding?> load() async {
    final raw = await store.read(_key);
    if (raw == null || raw.isEmpty) return null;
    try {
      final j = jsonDecode(raw);
      if (j is Map) return DeviceBinding.tryFromJson(j.cast());
    } catch (_) {
      // 损坏的绑定不静默当未绑定误导重绑：清掉并回 null，页面明示未绑定。
      await store.delete(_key);
    }
    return null;
  }

  Future<void> save(DeviceBinding binding) =>
      store.write(_key, jsonEncode(binding.toJson()));

  Future<void> clear() => store.delete(_key);
}
