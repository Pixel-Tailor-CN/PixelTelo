package vip.mystery0.pixel.telo.data.diagnostics

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread

/** 所有源只在用户提交时读取。逐行写 ZIP，不在磁盘上留下原始 logcat 副本。 */
class DiagnosticBundleCollector(context: Context) {
    private val state = DiagnosticState(context)
    data class Bundle(val file: File, val replacements: Int)

    fun collect(crash: CrashRecord?, stack: String?, backend: String?): Bundle {
        val stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss", Locale.ROOT))
        // 清理进程异常退出后遗留的临时包，不影响另一进程正在进行的上传。
        val root = DiagnosticLogStore.root
        root.listFiles()?.filter { it.name.startsWith("pixeltelo_diag_") && it.name.endsWith(".zip") &&
            System.currentTimeMillis() - it.lastModified() > 86_400_000L }?.forEach { it.delete() }
        val file = File(root, "pixeltelo_diag_"+stamp+"_"+UUID.randomUUID().toString().take(8)+".zip")
        val summary = mutableListOf<String>()
        var replacements = 0
        try {
            ZipOutputStream(file.outputStream().buffered()).use { zip ->
                fun entry(name: String, mib: Int, read: ((String) -> Boolean) -> Boolean) {
                    zip.putNextEntry(ZipEntry(name))
                    var size = 0
                    var truncated = false
                    val before = replacements
                    val result = runCatching {
                        read { line ->
                            val safe = DiagnosticRedactor.generatedLine(line)
                            val bytes = (safe.text + "\n").toByteArray()
                            if (size + bytes.size > mib * 1024 * 1024) {
                                truncated = true
                            } else {
                                zip.write(bytes)
                                size += bytes.size
                                replacements += safe.replacements
                            }
                            !truncated
                        }
                    }
                    zip.closeEntry()
                    val status = result.exceptionOrNull()?.javaClass?.simpleName ?: "ok"
                    summary += "$name status=$status bytes=$size replacements="+(replacements-before)+" truncated=$truncated"
                }
                entry("app_state.txt", 1) { emit -> state.snapshot(backend).lineSequence().all(emit) }
                entry("app_diagnostics.log", 3) { emit ->
                    DiagnosticLogStore.flushSync()
                    DiagnosticLogStore.logFiles().filter { it.isFile }.all { it.useLines { lines -> lines.all(emit) } }
                }
                // 页面未选择崩溃时不回捞已忽略或已上报的旧堆栈。
                if (crash != null || stack != null) entry("crash_latest.log", 1) { emit ->
                    val source = crash?.let(DiagnosticLogStore::file)
                    if (source?.isFile == true) source.useLines { it.all(emit) }
                    else stack?.lineSequence()?.all(emit) ?: error("Missing crash file")
                }
                entry("app_logcat.txt", 2) { emit ->
                    collectLogcat { line, masked ->
                        if (masked) replacements++
                        emit(line)
                    }
                }
                entry("summary.txt", 1) { emit -> summary.all(emit) }
            }
            return Bundle(file, replacements)
        } catch (e: Throwable) {
            file.delete()
            throw e
        }
    }

    private fun collectLogcat(emit: (String, Boolean) -> Boolean): Boolean {
        // 按应用 UID 的默认可见范围采集，让独立报告进程也能提取主进程退出前的白名单事件。
        val process = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", "3000")
            .redirectErrorStream(true).start()
        val watchdog = thread(isDaemon = true, name = "logcat-watchdog") {
            try {
                Thread.sleep(5000)
                process.destroyForcibly()
            } catch (_: InterruptedException) {
                // 正常读完后取消看门狗。
            }
        }
        try {
            // 只保留固定事件文案和系统生成的头部。第三方正文可能含无键名的隐私数据。
            val events = setOf(
                "Contact found, allowing call", "White list hit", "Black list hit",
                "Offline query only completed", "Explicit international number skipped",
                "Screening lookup failed, allowing call", "Screening decision failed, allowing call",
                "Screening response failed, skipping decision history", "Screening decision history update failed",
                "Failed to show incoming call overlay", "Local label lookup failed", "Local lookup failed",
                "Phone number has no directory label", "Spam number found", "Directory label found",
                "Local database validation failed", "Local database lookup failed",
            )
            val header = Regex("""^(\d\d-\d\d\s+\d\d:\d\d:\d\d\.\d+\s+\d+\s+\d+\s+[VDIWEFA])\s+([^:]+):""")
            val tags = setOf("AndroidRuntime", "ActivityThread", "Choreographer", "SQLiteLog", "WindowManager",
                "TeloCallScreeningService", "TeloDirectoryProvider", "SpamNumberRepository",
                "CallStateReceiver", "SyncRepository", "PhoneLocationRepository", "IncomingCallOverlay")
            return process.inputStream.bufferedReader().useLines { lines ->
                lines.take(3000).all { line ->
                    val match = header.find(line) ?: return@all true
                    val tag = match.groupValues[2].trim().takeIf { it in tags } ?: "other"
                    val message = line.substring(match.range.last + 1).trim().takeIf { tag in tags && it in events }
                    emit(match.groupValues[1]+" $tag "+(message ?: "<REDACTED>"), message == null)
                }
            }
        } finally {
            watchdog.interrupt()
            process.destroyForcibly()
        }
    }
}
