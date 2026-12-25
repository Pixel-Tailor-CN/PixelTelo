package vip.mystery0.pixel.telo.data.diagnostics

import java.net.URI

/** 按完整行脱敏。敏感字段吞掉行尾，避免多词姓名、带空格的凭据及嵌套正文残留。 */
object DiagnosticRedactor {
    data class Result(val text: String, val replacements: Int)

    private val url = Regex("""(?i)https?://[^\s<>"']+""")
    private val official = setOf("pixeltelo.api.mystery0.vip", "pixel.mystery0.vip", "pixel.mystery0.app")
    private val sensitive = Regex(
        """(?i)(?:(?<!\w)[\w.-]{0,64}(?:token|secret|password|passwd|authorization|pin|body|name|label|address|recipient|sender|number|imsi|iccid|eid|imei|meid|esn|msisdn|mdn|subscriber_?id|installation_?id|instance_?id|android_?id|device_?id|simSerialNumber|cardId|cardString|contact|request|response)|姓名|联系人|号码)["']?\s*[:=].*"""
    )
    private val credentials = Regex("""(?i)(?:bearer\s+|sha256/|(?:tel|sms|smsto|mms|mmsto):).*""")
    // 社区安装身份由 32 个随机字节经无填充 Base64 URL 编码，裸值也需屏蔽。
    private val opaqueId = Regex("""[A-Za-z0-9_-]{43,}""")
    private val uuid = Regex("""(?i)[\da-f]{8}(?:-[\da-f]{4}){3}-[\da-f]{12}|[\da-f]{32,}""")
    private val ipv4 = Regex("""(?:\d{1,3}\.){3}\d{1,3}""")
    private val ipv6 = Regex("""(?i)(?<![\da-f:])(?:[\da-f]{0,4}:){2,7}[\da-f]{0,4}(?:%[\w.-]+)?""")
    private val phone = Regex("""(?:[+＋(（]?\d[\p{Zs}\t().（）/‐‑–—-]*){5,31}\d+""")

    private val header = Regex(
        """^(?:\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d(?:\.\d+)?Z |\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+[VDIWEFA]\s+)"""
    )
    private val deviceKeys = setOf(
        "buildFingerprint", "romDisplay", "appVersion", "androidVersion", "deviceManufacturer", "deviceModel",
        "appVersionCode", "sdkInt", "brand", "device", "securityPatch", "mast.db.version", "phone_location.db.version",
    )
    private val metric = Regex("""(?:\bbytes|\b\w+\.count|\bgeneration)=\d+""")
    private val safeDate = Regex("""\d{4}-\d\d-\d\d""")

    /** 仅程序生成的完整字段和日志头可以保留数字，用户输入不能借伪造键名绕过脱敏。 */
    internal fun generatedLine(line: String): Result {
        if (line.substringBefore('=') in deviceKeys) return metadata(line)
        val prefix = header.find(line)?.value.orEmpty()
        val result = redactLine(line.removePrefix(prefix), generated = true)
        return result.copy(text = prefix + result.text)
    }

    /** 构建标识经常包含日期、长数字和点分版本号，仅过滤敏感字段、凭据与地址链接。 */
    internal fun metadata(line: String): Result = redactLine(line, metadataOnly = true)

    fun redactLine(line: String): Result = redactLine(line, generated = false)

    private fun redactLine(line: String, generated: Boolean = false, metadataOnly: Boolean = false): Result {
        var value = line
        var count = 0
        fun replace(pattern: Regex, replacement: String, keep: (String) -> Boolean = { false }) {
            value = pattern.replace(value) {
                if (keep(it.value)) it.value else {
                    count++
                    replacement
                }
            }
        }
        replace(url, "<REDACTED_URL>") { raw ->
            runCatching {
                val uri = URI(raw)
                val host = uri.host?.lowercase()
                uri.rawUserInfo == null && uri.port == -1 && uri.rawQuery == null && uri.rawFragment == null &&
                    (host in official || host == "github.com" &&
                        uri.rawPath.split('/').getOrNull(1) == "Pixel-Tailor-CN")
            }.getOrDefault(false)
        }
        replace(sensitive, "<REDACTED>")
        replace(credentials, "<REDACTED>")
        if (metadataOnly) return Result(value, count)
        replace(opaqueId, "<REDACTED_ID>")
        replace(uuid, "<REDACTED_ID>")
        replace(ipv4, "<REDACTED_IP>") { it == "127.0.0.1" }
        replace(ipv6, "<REDACTED_IP>") {
            it == "::1" || ("::" !in it && it.count { c -> c == ':' } == 2)
        }
        val metrics = if (generated) metric.findAll(value).map { it.value.substringAfter('=') }.toSet() else emptySet()
        replace(phone, "<REDACTED_PHONE>") { generated && (it in metrics || safeDate.matches(it)) }
        return Result(value, count)
    }

    fun text(value: String) = value.lineSequence().joinToString("\n") { redactLine(it).text }
}
