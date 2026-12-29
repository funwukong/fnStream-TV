package app.fnstream.mobile.core

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 脱敏诊断日志：只记时间/接口路径/状态/耗时/错误类型，绝不记密码、令牌、完整播放地址。 */
object Diag {
    private const val MAX = 300
    private val lines = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    @Synchronized
    fun log(tag: String, message: String) {
        val safe = sanitize(message)
        lines.addLast("${fmt.format(Date())} [$tag] $safe")
        while (lines.size > MAX) lines.removeFirst()
    }

    @Synchronized
    fun dump(): String = lines.joinToString("\n").ifEmpty { "（暂无诊断记录）" }

    @Synchronized
    fun clear() = lines.clear()

    fun sanitize(raw: String): String {
        var s = raw
        // 去掉 query 串（可能带签名/令牌）
        s = s.replace(Regex("""(https?://[^\s?]+)\?[^\s]*"""), "$1?…")
        // 常见凭证键值
        s = s.replace(
            Regex("""(?i)(token|password|passwd|cookie|authorization|sign|sig|key)\s*[:=]\s*[^\s,;]+"""),
            "$1=***"
        )
        // 长十六进制/令牌形态
        s = s.replace(Regex("""\b[0-9a-fA-F]{32,}\b"""), "***")
        return s.take(300)
    }
}
