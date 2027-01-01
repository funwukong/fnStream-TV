package app.fnstream.mobile.core

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * 会话存储：密码永不保存；令牌用 Android Keystore 的 AES-GCM 密钥加密后落盘。
 * allowBackup=false，卸载即清除。证书指纹（非秘密）明文保存，按主机区分。
 */
class SessionStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("fnstream_session", Context.MODE_PRIVATE)

    fun saveSession(session: Session) {
        prefs.edit().putString(KEY_SESSION, encrypt(SessionCodec.encode(session))).apply()
        addServer(session)
    }

    /** 多服务器/多地址：每条保留各自配对令牌，加密保存；证书 pin 按主机分开存。 */
    fun loadServers(): List<Session> {
        val raw = prefs.getString(KEY_SERVERS, null) ?: return emptyList()
        val json = try { decrypt(raw) } catch (_: Exception) { return emptyList() }
        val arr = try { org.json.JSONArray(json) } catch (_: Exception) {
            return emptyList()
        }
        val out = mutableListOf<Session>()
        for (i in 0 until arr.length()) {
            SessionCodec.decode(arr.optString(i))?.let { out += it }
        }
        return out
    }

    fun addServer(session: Session) {
        val list = loadServers().filter {
            !(it.base == session.base && it.username == session.username)
        } + session
        val arr = org.json.JSONArray()
        list.forEach { arr.put(SessionCodec.encode(it)) }
        prefs.edit().putString(KEY_SERVERS, encrypt(arr.toString())).apply()
    }

    fun removeServer(session: Session) {
        val list = loadServers().filter {
            !(it.base == session.base && it.username == session.username)
        }
        val arr = org.json.JSONArray()
        list.forEach { arr.put(SessionCodec.encode(it)) }
        prefs.edit().putString(KEY_SERVERS, encrypt(arr.toString())).apply()
    }

    fun loadSession(): Session? {
        val raw = prefs.getString(KEY_SESSION, null) ?: return null
        val json = try {
            decrypt(raw)
        } catch (_: Exception) {
            return null
        }
        return SessionCodec.decode(json)
    }

    /** TMDB Key：用户在设置里填，Keystore 加密保存，可清除。 */
    fun saveTmdbKey(key: String) {
        if (key.isBlank()) clearTmdbKey()
        else prefs.edit().putString(KEY_TMDB, encrypt(key.trim())).apply()
    }
    fun loadTmdbKey(): String {
        val raw = prefs.getString(KEY_TMDB, null) ?: return ""
        return try { decrypt(raw) } catch (_: Exception) { "" }
    }
    fun clearTmdbKey() { prefs.edit().remove(KEY_TMDB).apply() }

    /** IPTV 直播订阅地址（用户自填，可能带令牌，只存本机不记日志）。 */
    fun loadIptvUrl(): String = prefs.getString(KEY_IPTV_URL, "") ?: ""
    fun saveIptvUrl(url: String) {
        if (url.isBlank()) prefs.edit().remove(KEY_IPTV_URL).apply()
        else prefs.edit().putString(KEY_IPTV_URL, url.trim()).apply()
    }

    /** 上次冷启动首屏耗时 ms（设置/诊断显示）。 */
    fun saveStartupMs(ms: Long) {
        if (ms >= 0) prefs.edit().putLong(KEY_STARTUP_MS, ms).apply()
    }

    /** 最近观看缓存（冷启动首屏先显，后台刷新覆盖）。 */
    fun loadRecentCache(): List<MediaItem> =
        RecentCacheCodec.decode(prefs.getString(KEY_RECENT, "") ?: "")
    fun saveRecentCache(items: List<MediaItem>) {
        prefs.edit().putString(KEY_RECENT, RecentCacheCodec.encode(items)).apply()
    }

    /**
     * 直接订阅列表（直播/点播多条）：1.0.15 收敛为一份
     * Keystore 加密存储。旧版明文 direct_subs + 明文 iptv_url
     * 两份重复存同一地址（可能带令牌）；首次读取迁移到加密
     * 键并删除两份明文，之后只读写加密键。
     */
    fun loadDirectSubs(): List<DirectSub> {
        prefs.getString(KEY_DIRECT_SUBS_ENC, null)?.let { raw ->
            val json = try { decrypt(raw) } catch (_: Exception) { "" }
            return DirectSubCodec.decode(json)
        }
        val plain = DirectSubCodec.decode(
            prefs.getString(KEY_DIRECT_SUBS, "") ?: ""
        )
        val legacy = loadIptvUrl()
        val migrated = when {
            plain.isNotEmpty() -> plain
            legacy.isNotEmpty() -> listOf(
                DirectSub("legacy-live", "直播订阅", legacy, DirectSubKind.LIVE)
            )
            else -> emptyList()
        }
        if (migrated.isNotEmpty() ||
            prefs.contains(KEY_DIRECT_SUBS) || prefs.contains(KEY_IPTV_URL)
        ) {
            saveDirectSubs(migrated)
        }
        return migrated
    }

    fun saveDirectSubs(subs: List<DirectSub>) {
        prefs.edit()
            .putString(
                KEY_DIRECT_SUBS_ENC,
                encrypt(DirectSubCodec.encode(subs)),
            )
            .remove(KEY_DIRECT_SUBS)
            .remove(KEY_IPTV_URL)
            .apply()
    }

    /**
     * 上回直播频道/线路（首页进直播直达播放）：只存频道名与
     * 同名线路序号，不存播放地址原文。
     */
    fun saveLastLive(name: String, lineIndex: Int) {
        prefs.edit()
            .putString(KEY_LAST_LIVE_NAME, name)
            .putInt(KEY_LAST_LIVE_LINE, lineIndex.coerceAtLeast(0))
            .apply()
    }

    fun loadLastLive(): Pair<String, Int> =
        (prefs.getString(KEY_LAST_LIVE_NAME, "") ?: "") to
            prefs.getInt(KEY_LAST_LIVE_LINE, 0)

    /** 上次页面（启动直达记住，优化9）；服务器由已保存会话记住。 */
    fun loadLastScreen(): String = prefs.getString(KEY_LAST_SCREEN, "") ?: ""
    fun saveLastScreen(name: String) {
        prefs.edit().putString(KEY_LAST_SCREEN, name).apply()
    }

    /** 最近观看本地隐藏（服务端无历史删除接口时本地隐藏，明示用户）。 */
    fun loadHiddenRecent(): Set<String> =
        (prefs.getString(KEY_HIDDEN_RECENT, "") ?: "")
            .split("\n").filter { it.isNotBlank() }.toSet()

    fun hideRecent(guid: String) = hideRecentMany(listOf(guid))

    fun hideRecentMany(guids: Collection<String>) {
        if (guids.isEmpty()) return
        val next = loadHiddenRecent() + guids
        prefs.edit().putString(KEY_HIDDEN_RECENT, next.joinToString("\n")).apply()
    }

    /** fpk 飞流直播偏好：单独库勾选/合并互切/动态分类隐藏，持久化。 */
    fun loadZhiboPrefs(): ZhiboPrefs = ZhiboPrefs(
        enabled = prefs.getBoolean(KEY_ZHIBO_ENABLED, true),
        mode = if (prefs.getString(KEY_ZHIBO_MODE, "") == "switch") {
            LiveSourceMode.SWITCH
        } else {
            LiveSourceMode.MERGE
        },
        hiddenCategories = (prefs.getString(KEY_ZHIBO_HIDDEN_CATS, "") ?: "")
            .split("\n").filter { it.isNotBlank() }.toSet(),
    )

    fun saveZhiboPrefs(prefsValue: ZhiboPrefs) {
        prefs.edit()
            .putBoolean(KEY_ZHIBO_ENABLED, prefsValue.enabled)
            .putString(
                KEY_ZHIBO_MODE,
                if (prefsValue.mode == LiveSourceMode.SWITCH) "switch" else "merge",
            )
            .putString(
                KEY_ZHIBO_HIDDEN_CATS,
                prefsValue.hiddenCategories.joinToString("\n"),
            )
            .apply()
    }

    /**
     * 退出/失效清除（1.0.15）：当前会话令牌 + 多服务器列表中
     * 当前服务器条目（旧版只删当前会话，servers_enc 里同一
     * 令牌还在，退出后仍可切回）+ 账号相关缓存（最近观看、
     * 隐藏记录、上回直播/页面）。订阅、主题、播放设置是
     * 本机偏好不删；证书 pin 不删（非秘密，重登免确认）。
     */
    fun clearSession() {
        loadSession()?.let { removeServer(it) }
        prefs.edit()
            .remove(KEY_SESSION)
            .remove(KEY_RECENT)
            .remove(KEY_HIDDEN_RECENT)
            .remove(KEY_LAST_LIVE_NAME)
            .remove(KEY_LAST_LIVE_LINE)
            .remove(KEY_LAST_SCREEN)
            .apply()
    }

    fun trustedFingerprint(host: String): String? =
        prefs.getString("cert_$host", null)

    fun trustFingerprint(host: String, fingerprint: String) {
        prefs.edit().putString("cert_$host", fingerprint).apply()
    }

    fun clearTrustedCerts() {
        val editor = prefs.edit()
        prefs.all.keys.filter { it.startsWith("cert_") }.forEach { editor.remove(it) }
        editor.apply()
    }

    private fun secretKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(KEY_ALIAS, null) as? KeyStore.SecretKeyEntry)?.let {
            return it.secretKey
        }
        val generator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore"
        )
        generator.init(
            KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    private fun encrypt(plain: String): String {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey())
        val iv = cipher.iv
        val body = cipher.doFinal(plain.toByteArray(Charsets.UTF_8))
        return Base64.encodeToString(iv, Base64.NO_WRAP) + ":" +
            Base64.encodeToString(body, Base64.NO_WRAP)
    }

    private fun decrypt(raw: String): String {
        val parts = raw.split(":", limit = 2)
        require(parts.size == 2) { "bad cipher text" }
        val iv = Base64.decode(parts[0], Base64.NO_WRAP)
        val body = Base64.decode(parts[1], Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, secretKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(body), Charsets.UTF_8)
    }

    private companion object {
        const val KEY_SESSION = "session_enc"
        const val KEY_TMDB = "tmdb_key_enc"
        const val KEY_SERVERS = "servers_enc"
        const val KEY_ALIAS = "fnstream_session_key"
        const val KEY_IPTV_URL = "iptv_url"
        const val KEY_STARTUP_MS = "startup_ms"
        const val KEY_RECENT = "recent_cache"
        const val KEY_DIRECT_SUBS = "direct_subs"
        const val KEY_DIRECT_SUBS_ENC = "direct_subs_enc"
        const val KEY_LAST_SCREEN = "last_screen"
        const val KEY_LAST_LIVE_NAME = "last_live_name"
        const val KEY_LAST_LIVE_LINE = "last_live_line"
        const val KEY_HIDDEN_RECENT = "hidden_recent"
        const val KEY_ZHIBO_ENABLED = "zhibo_enabled"
        const val KEY_ZHIBO_MODE = "zhibo_mode"
        const val KEY_ZHIBO_HIDDEN_CATS = "zhibo_hidden_cats"
    }
}

/**
 * 会话 JSON 编解码（纯逻辑，可单测；落盘前由 SessionStore 用 Keystore 加密）。
 * 旧版会话无 mode 字段，按原生模式读，覆盖升级不丢登录态。
 */
object SessionCodec {
    fun encode(session: Session): String = JSONObject()
        .put("base", session.base)
        .put("username", session.username)
        .put("token", session.token)
        .put("mode", session.mode.name.lowercase())
        .put("is_admin", session.isAdmin)
        .put("device_name", session.deviceName)
        .toString()

    fun decode(json: String): Session? {
        val obj = try {
            JSONObject(json)
        } catch (_: Exception) {
            return null
        }
        val base = obj.optString("base")
        val token = obj.optString("token")
        if (base.isEmpty() || token.isEmpty()) return null
        val mode = if (obj.optString("mode").equals("device", true)) {
            SessionMode.DEVICE
        } else {
            SessionMode.NATIVE
        }
        return Session(
            base = base,
            username = obj.optString("username"),
            token = token,
            mode = mode,
            isAdmin = obj.optBoolean("is_admin", false) || obj.optInt("is_admin", 0) == 1,
            deviceName = obj.optString("device_name"),
        )
    }
}
