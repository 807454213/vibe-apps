package local.reply.assistant

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class AppSettings(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    var onboardingSeen: Boolean
        get() = prefs.getBoolean("onboarding_seen_v1", consent)
        set(value) { prefs.edit().putBoolean("onboarding_seen_v1", value).apply() }
    fun withdrawReadingConsent() {
        serviceConsent = false
        prefs.edit().putBoolean("enabled", false).putBoolean("consent_v1", false)
            .putBoolean("local_wechat_vision", false).putBoolean("local_vision_consent_v1", false)
            .putBoolean("skip_crop_confirmation_v1", false).putBoolean("onboarding_seen_v1", true).apply()
    }
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(value) { prefs.edit().putBoolean("enabled", value).apply() }
    var consent: Boolean
        get() = prefs.getBoolean("consent_v1", false)
        set(value) { prefs.edit().putBoolean("consent_v1", value).apply() }
    var compatibilityMode: Boolean
        get() = prefs.getBoolean("compatibility_mode", true)
        set(value) { prefs.edit().putBoolean("compatibility_mode", value).apply() }
    var autoDetectChats: Boolean
        get() = prefs.getBoolean("auto_detect_chats", true)
        set(value) { prefs.edit().putBoolean("auto_detect_chats", value).apply() }
    var localWechatVision: Boolean
        get() = prefs.getBoolean("local_wechat_vision", false)
        set(value) { prefs.edit().putBoolean("local_wechat_vision", value).apply() }
    var localVisionConsent: Boolean
        get() = prefs.getBoolean("local_vision_consent_v1", false)
        set(value) { prefs.edit().putBoolean("local_vision_consent_v1", value).apply() }
    var directFill: Boolean
        get() = prefs.getBoolean("direct_fill_v1", true)
        set(value) { prefs.edit().putBoolean("direct_fill_v1", value).apply() }
    var skipCropConfirmation: Boolean
        get() = prefs.getBoolean("skip_crop_confirmation_v1", false)
        set(value) { prefs.edit().putBoolean("skip_crop_confirmation_v1", value).apply() }
    var enabledChatPackages: Set<String>
        get() = prefs.getStringSet("enabled_chat_packages", null)?.toSet() ?: ChatApp.entries.map { it.packageName }.toSet()
        set(value) { prefs.edit().putStringSet("enabled_chat_packages", value.toSet()).apply() }
    fun chatApp(packageName: String?): ChatApp? {
        if (packageName == null || packageName !in enabledChatPackages) return null
        ChatApp.fromPackage(packageName)?.let { return it }
        // Package name is an identity; a UI label is resolved only by the application picker.
        return ChatApp(packageName, packageName)
    }
    val modelId: String get() = prefs.getString("model_id", "") ?: ""
    val hasKey: Boolean get() = prefs.contains("key_ciphertext")
    val personalModelConfigured: Boolean get() = hasKey && modelId.isNotBlank()
    var usesManagedService: Boolean
        get() = prefs.getString("service_mode_v1", null)?.let { it == "managed" } ?: (!hasKey && modelId.isBlank())
        set(value) { prefs.edit().putString("service_mode_v1", if (value) "managed" else "personal").apply() }
    val serviceConfigured: Boolean get() = try { ServiceAddress.normalize(BuildConfig.SERVICE_BASE_URL, BuildConfig.DEBUG); true } catch (_: Exception) { false }
    val configured: Boolean get() = if (usesManagedService) serviceConfigured else personalModelConfigured
    private val serviceScope: String get() = java.security.MessageDigest.getInstance("SHA-256")
        .digest(BuildConfig.SERVICE_BASE_URL.trim().trimEnd('/').toByteArray()).joinToString("") { "%02x".format(it) }.take(24)
    var serviceConsent: Boolean
        get() = prefs.getInt("service_consent_version_$serviceScope", 0) >= 2
        set(value) { prefs.edit().putInt("service_consent_version_$serviceScope", if(value) 2 else 0).putBoolean("service_consent_$serviceScope", value).apply() }
    var pendingCheckout: String
        get() = readServiceSecret("service_${serviceScope}_checkout")
        set(value) { writeServiceSecret("service_${serviceScope}_checkout", value) }
    private fun readServiceSecret(name: String): String {
        if (!prefs.contains(name + "_cipher")) return ""
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, Base64.decode(prefs.getString(name + "_iv", ""), Base64.NO_WRAP)))
            return String(cipher.doFinal(Base64.decode(prefs.getString(name + "_cipher", ""), Base64.NO_WRAP)), Charsets.UTF_8)
        } catch (_: Exception) { throw ReplyFailure(FailureKind.SERVICE_AUTH) }
    }
    private fun writeServiceSecret(name: String, value: String) {
        val edit = prefs.edit()
        if (value.isEmpty()) { edit.remove(name + "_cipher").remove(name + "_iv") }
        else {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding"); cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            edit.putString(name + "_cipher", Base64.encodeToString(cipher.doFinal(value.toByteArray()), Base64.NO_WRAP))
                .putString(name + "_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
        }
        if (!edit.commit()) throw ReplyFailure(FailureKind.SERVICE_AUTH)
    }
    fun serviceSession(): ServiceSession {
        val prefix = "service_${serviceScope}_"
        return object : ServiceSession {
            override var token: String
                get() = readServiceSecret(prefix + "token")
                set(value) { writeServiceSecret(prefix + "token", value) }
            override val installationSecret: String get() = synchronized(this@AppSettings) {
                readServiceSecret(prefix + "installation").ifBlank {
                    (java.util.UUID.randomUUID().toString().replace("-", "") + java.util.UUID.randomUUID().toString().replace("-", ""))
                        .also { writeServiceSecret(prefix + "installation", it) }
                }
            }
            override var loginRequired: Boolean
                get() = prefs.getBoolean(prefix + "login_required", false)
                set(value) { prefs.edit().putBoolean(prefix + "login_required", value).apply() }
            override var accountJson: String
                get() = prefs.getString(prefix + "account", "").orEmpty()
                set(value) { prefs.edit().putString(prefix + "account", value).apply() }
            override val consent: Boolean get() = serviceConsent
        }
    }
    val hasPersonalProfile: Boolean get() = prefs.contains("profile_ciphertext_v1")
    val usePersonalProfile: Boolean get() = prefs.getBoolean("use_personal_profile_v1", false)
    fun personalProfile(): PersonalProfile {
        if (!hasPersonalProfile) return PersonalProfile()
        try {
            val encrypted = Base64.decode(prefs.getString("profile_ciphertext_v1", null), Base64.NO_WRAP)
            val iv = Base64.decode(prefs.getString("profile_iv_v1", null), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            return PersonalProfile.fromJson(String(cipher.doFinal(encrypted), Charsets.UTF_8))
        } catch (_: Exception) { throw ReplyFailure(FailureKind.PROFILE) }
    }
    fun savePersonalProfile(profile: PersonalProfile, use: Boolean) {
        val clean = profile.normalized()
        if (!clean.hasContent) { clearPersonalProfile(); return }
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(clean.toJson().toByteArray(Charsets.UTF_8))
            if (!prefs.edit().putString("profile_ciphertext_v1", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                    .putString("profile_iv_v1", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
                    .putBoolean("use_personal_profile_v1", use).commit()) throw ReplyFailure(FailureKind.PROFILE)
        } catch (_: Exception) { throw ReplyFailure(FailureKind.PROFILE) }
    }
    fun clearPersonalProfile() {
        if (!prefs.edit().remove("profile_ciphertext_v1").remove("profile_iv_v1")
                .remove("use_personal_profile_v1").commit()) throw ReplyFailure(FailureKind.PROFILE)
    }
    fun profileForGeneration(): PersonalProfile? = if (usePersonalProfile) personalProfile().takeIf { it.hasContent } else null
    var bubbleY: Float
        get() = prefs.getFloat("bubble_y", .45f)
        set(value) { prefs.edit().putFloat("bubble_y", value.coerceIn(.08f, .9f)).apply() }
    var bubbleRight: Boolean
        get() = prefs.getBoolean("bubble_right", true)
        set(value) { prefs.edit().putBoolean("bubble_right", value).apply() }
    var bubbleAutoHide: Boolean
        get() = prefs.getBoolean("bubble_auto_hide", true)
        set(value) { prefs.edit().putBoolean("bubble_auto_hide", value).apply() }

    private fun secretKey(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        val alias = "reply-assistant-api-key-v1"
        (store.getKey(alias, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setRandomizedEncryptionRequired(true).build())
        }.generateKey()
    }

    fun save(model: String, newKey: String) {
        if (!Regex("[a-zA-Z0-9._:/-]{1,180}").matches(model)) throw ReplyFailure(FailureKind.CONFIG)
        val editor = prefs.edit().putString("model_id", model)
        if (newKey.isNotBlank()) {
            if (newKey.contains('\n') || newKey.contains('\r')) throw ReplyFailure(FailureKind.CONFIG)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, secretKey())
            val encrypted = cipher.doFinal(newKey.toByteArray(Charsets.UTF_8))
            editor.putString("key_ciphertext", Base64.encodeToString(encrypted, Base64.NO_WRAP))
                .putString("key_iv", Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
        }
        if (!hasKey && newKey.isBlank()) throw ReplyFailure(FailureKind.CONFIG)
        if (!editor.commit()) throw ReplyFailure(FailureKind.CONFIG)
    }

    fun modelConfig(): ModelConfig {
        try {
            val encrypted = Base64.decode(prefs.getString("key_ciphertext", null) ?: throw ReplyFailure(FailureKind.CONFIG), Base64.NO_WRAP)
            val iv = Base64.decode(prefs.getString("key_iv", null) ?: throw ReplyFailure(FailureKind.CONFIG), Base64.NO_WRAP)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
            return ModelConfig(String(cipher.doFinal(encrypted), Charsets.UTF_8), modelId)
        } catch (_: Exception) { throw ReplyFailure(FailureKind.CONFIG) }
    }

    fun clearKey() { prefs.edit().remove("key_ciphertext").remove("key_iv").putBoolean("enabled", false).apply() }
}
