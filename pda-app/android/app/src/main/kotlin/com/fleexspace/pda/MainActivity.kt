package com.fleexspace.pda

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodChannel
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * PDA 硬件扫码广播接收（设计 §2.1/§4）。
 * 四厂商 action 动态注册（安卓 8+ 静态隐式广播受限），extras 原样透传 Dart
 * 适配层 VendorProfiles 收口，厂商差异不进业务代码。
 * Zebra DataWedge profile 编程创建与 Honeywell Data Intent 开启为真机实施步，
 * 登记在 pda-app/README（脚手架期只收广播）。
 */
class MainActivity : FlutterActivity() {
    private var receiver: BroadcastReceiver? = null

    companion object {
        private val SCAN_ACTIONS = listOf(
            "android.intent.action.SCANRESULT", // 优博讯 UROVO
            "nlscan.action.SCANNER_RESULT", // 新大陆 Newland
            "com.fleexspace.pda.SCAN", // Zebra DataWedge Intent 输出（自定义）
            "com.fleexspace.pda.HONEYWELL", // Honeywell Data Intent（自定义）
        )
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        registerSecureStore(flutterEngine)
        EventChannel(flutterEngine.dartExecutor.binaryMessenger, "com.fleexspace.pda/scan_events")
            .setStreamHandler(object : EventChannel.StreamHandler {
                override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                    val filter = IntentFilter().apply { SCAN_ACTIONS.forEach { addAction(it) } }
                    receiver = object : BroadcastReceiver() {
                        override fun onReceive(context: Context, intent: Intent) {
                            val extras = mutableMapOf<String, Any?>()
                            intent.extras?.keySet()?.forEach { key ->
                                val v = intent.extras?.get(key)
                                if (v is String) extras[key] = v
                            }
                            events.success(mapOf("action" to intent.action, "extras" to extras))
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        registerReceiver(receiver, filter)
                    }
                }

                override fun onCancel(arguments: Any?) {
                    receiver?.let { unregisterReceiver(it) }
                    receiver = null
                }
            })
    }

    /**
     * 安全存储（设备凭证）：AndroidKeyStore AES-GCM 加密后存 filesDir，
     * 密钥不出 Keystore；appDir 供离线队列文件落点；deviceInfo 供注册预填。
     * 零第三方依赖（pub.dev 不可达环境下不引 flutter_secure_storage/path_provider）。
     */
    private fun registerSecureStore(flutterEngine: FlutterEngine) {
        MethodChannel(flutterEngine.dartExecutor.binaryMessenger, "com.fleexspace.pda/secure_store")
            .setMethodCallHandler { call, result ->
                try {
                    when (call.method) {
                        "appDir" -> result.success(filesDir.absolutePath)
                        "deviceInfo" -> result.success(
                            mapOf(
                                // 安卓 10+ Build.SERIAL 受限回 unknown，用 ANDROID_ID 作稳定标识
                                "serial" to (Settings.Secure.getString(
                                    contentResolver, Settings.Secure.ANDROID_ID
                                ) ?: ""),
                                "manufacturer" to Build.MANUFACTURER,
                                "model" to Build.MODEL,
                            )
                        )
                        "write" -> {
                            val key = call.argument<String>("key")!!
                            val value = call.argument<String>("value")!!
                            secureFile(key).writeText(encrypt(value))
                            result.success(null)
                        }
                        "read" -> {
                            val f = secureFile(call.argument<String>("key")!!)
                            result.success(if (f.exists()) decrypt(f.readText()) else null)
                        }
                        "delete" -> {
                            secureFile(call.argument<String>("key")!!).delete()
                            result.success(null)
                        }
                        else -> result.notImplemented()
                    }
                } catch (e: Exception) {
                    result.error("SECURE_STORE", e.message, null)
                }
            }
    }

    private fun secureFile(key: String): File =
        File(filesDir, "secure_" + key.replace(Regex("[^A-Za-z0-9_-]"), "_") + ".enc")

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry("fleex_pda_key", null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(
                "fleex_pda_key",
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build()
        )
        return gen.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(body, Base64.NO_WRAP)
    }

    private fun decrypt(stored: String): String {
        val (ivB64, bodyB64) = stored.split(":", limit = 2)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(
            Cipher.DECRYPT_MODE, secretKey(),
            GCMParameterSpec(128, Base64.decode(ivB64, Base64.NO_WRAP))
        )
        return String(cipher.doFinal(Base64.decode(bodyB64, Base64.NO_WRAP)), Charsets.UTF_8)
    }
}
