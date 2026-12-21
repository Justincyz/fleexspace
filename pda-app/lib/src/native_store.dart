import 'package:flutter/services.dart';

import 'device_store.dart';

/// 原生安全存储：Android = AndroidKeyStore AES-GCM 加密后存 filesDir；
/// iOS = Keychain（工程补全时接，见 README 登记）。channel 名与扫码广播同前缀。
class NativeSecureStore implements SecureStore {
  NativeSecureStore({
    MethodChannel channel = const MethodChannel(
      'com.fleexspace.pda/secure_store',
    ),
  }) : _channel = channel;

  final MethodChannel _channel;

  @override
  Future<String?> read(String key) =>
      _channel.invokeMethod<String>('read', {'key': key});

  @override
  Future<void> write(String key, String value) =>
      _channel.invokeMethod<void>('write', {'key': key, 'value': value});

  @override
  Future<void> delete(String key) =>
      _channel.invokeMethod<void>('delete', {'key': key});

  @override
  Future<String> appDir() async =>
      await _channel.invokeMethod<String>('appDir') ??
      (throw StateError('原生未回应用目录'));
}

Future<DeviceInfo> loadDeviceInfo({
  MethodChannel channel = const MethodChannel(
    'com.fleexspace.pda/secure_store',
  ),
}) async {
  try {
    final raw = await channel.invokeMapMethod<String, Object?>('deviceInfo');
    if (raw != null) {
      return DeviceInfo(
        serial: raw['serial'] as String? ?? '',
        vendor: DeviceInfo.vendorFromManufacturer(
          raw['manufacturer'] as String? ?? '',
        ),
        model: raw['model'] as String? ?? '',
      );
    }
  } catch (_) {
    // 非安卓/通道未接：回空预填，注册页手工补，不阻断。
  }
  return const DeviceInfo(serial: '', vendor: 'PHONE', model: '');
}
