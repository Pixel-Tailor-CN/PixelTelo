package vip.mystery0.pixel.telo.data.diagnostics

import android.content.Context
import android.util.AtomicFile
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.RandomAccessFile
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

@Serializable
data class CrashRecord(
    val fileName: String,
    val exceptionType: String,
    val exceptionSummary: String,
    val createdAtMillis: Long,
    val foreground: Boolean,
    val backend: String?,
)

@Serializable
data class DiagnosticHistory(
    val feedbackCode: String,
    val source: String,
    val createdAtMillis: Long,
    val expiresAt: String,
    val exceptionType: String,
    val userNote: String,
)

/** 来电线程只投递事件。队列拥塞时舍弃日志，绝不回到调用线程执行磁盘操作。 */
object DiagnosticLogStore {
    internal val json = Json { ignoreUnknownKeys = true }
    private const val LIMIT = 1024 * 1024
    private val writer = ThreadPoolExecutor(
        1, 1, 0, TimeUnit.MILLISECONDS, ArrayBlockingQueue(512),
        { task -> Thread(task, "diagnostics").apply { isDaemon = true } },
        ThreadPoolExecutor.DiscardPolicy()
    )
    private lateinit var directory: Lazy<File>
    internal val root get() = directory.value
    private val crashes get() = File(root, "crashes").apply { mkdirs() }
    private val logs get() = File(root, "logs").apply { mkdirs() }
    private val metadataLock = Any()

    fun init(context: Context) {
        val app = context.applicationContext
        directory = lazy { File(app.noBackupFilesDir, "diagnostics").apply { mkdirs() } }
        writer.prestartCoreThread()
    }

    fun recordInfo(event: String) = enqueue("I", event)
    fun recordWarn(event: String) = enqueue("W", event)
    fun recordError(event: String, error: Throwable) = enqueue("E", "$event error="+error.javaClass.name)

    private fun enqueue(level: String, event: String) {
        val now = System.currentTimeMillis()
        writer.execute {
            try {
                val singleLine = event.replace('\r', ' ').replace('\n', ' ')
                val line = Instant.ofEpochMilli(now).toString() + " $level " +
                    DiagnosticRedactor.redactLine(singleLine).text.take(2048) + "\n"
                val bytes = line.toByteArray()
                val (oldest, previous, current) = logFiles()
                if (current.length() + bytes.size > LIMIT) {
                    oldest.delete()
                    if (previous.exists()) check(previous.renameTo(oldest))
                    check(current.renameTo(previous))
                }
                current.appendBytes(bytes)
            } catch (_: Exception) {
                // 诊断失败不影响业务，也不递归写日志。
            }
        }
    }

    fun logFiles(): List<File> {
        val dir = logs
        return listOf("diagnostics.log.2", "diagnostics.log.1", "diagnostics.log").map { File(dir, it) }
    }

    fun flushSync() {
        val latch = CountDownLatch(1)
        writer.execute { latch.countDown() }
        latch.await(1, TimeUnit.SECONDS)
    }

    /** 使用独立锁文件，原子替换 JSON 后其他进程仍锁定同一 inode。 */
    private fun <T> locked(block: () -> T): T = synchronized(metadataLock) {
        RandomAccessFile(File(root, "metadata.lock"), "rw").use { file ->
            file.channel.lock().use { block() }
        }
    }

    private val history get() = AtomicFile(File(root, "history.json"))
    private val pending get() = AtomicFile(File(root, "pending_crash.json"))

    private inline fun <reified T> AtomicFile.read(): T? =
        runCatching { json.decodeFromString<T>(readFully().decodeToString()) }.getOrNull()

    private fun AtomicFile.save(text: String) {
        val stream = startWrite()
        try {
            stream.write(text.toByteArray())
            finishWrite(stream)
        } catch (e: Throwable) {
            failWrite(stream)
            throw e
        }
    }

    fun history(): List<DiagnosticHistory> = locked { history.read<List<DiagnosticHistory>>().orEmpty() }
    fun pendingCrash(): CrashRecord? = locked {
        pending.read<CrashRecord>()?.takeIf { record ->
            runCatching { file(record).isFile }.getOrDefault(false)
        }
    }
    fun file(record: CrashRecord): File {
        require(record.fileName.matches(Regex("""crash_[\w-]+\.log""")))
        return File(crashes, record.fileName)
    }

    fun dismiss(record: CrashRecord) = locked { clearIfCurrent(record) }

    private fun clearIfCurrent(record: CrashRecord) {
        if (pending.read<CrashRecord>()?.fileName == record.fileName) pending.delete()
    }

    fun submitted(item: DiagnosticHistory, record: CrashRecord?) = locked {
        val items = listOf(item) + history.read<List<DiagnosticHistory>>().orEmpty()
        history.save(json.encodeToString(items.take(10)))
        record?.let(::clearIfCurrent)
    }

    fun writeCrashSync(record: CrashRecord, stack: String) {
        AtomicFile(file(record)).save(stack)
        locked {
            pending.save(json.encodeToString(record))
            crashes.listFiles().orEmpty().filter { it.name.endsWith(".log") && it != file(record) }
                .sortedByDescending { it.lastModified() }.drop(4).forEach { it.delete() }
        }
        flushSync()
    }

    /** 不拼接异常 message、线程名或对象文本，摘要只使用异常类型和定位帧。 */
    fun describe(error: Throwable, foreground: Boolean, backend: String?): Pair<CrashRecord, String> {
        val now = System.currentTimeMillis()
        val type = DiagnosticRedactor.text(error.javaClass.name)
        val location = error.stackTrace.firstOrNull { it.className.startsWith("vip.mystery0.") }
            ?: error.stackTrace.firstOrNull()
        val record = CrashRecord(
            "crash_"+now+"_"+UUID.randomUUID()+".log", type,
            DiagnosticRedactor.text(location?.toString() ?: type).take(300), now, foreground, backend
        )
        val header = Instant.ofEpochMilli(now).toString() + " foreground=$foreground\n"
        val stack = buildString {
            generateSequence(error) { it.cause }.take(12).forEachIndexed { index, cause ->
                if (index > 0) append("Caused by: ")
                appendLine(cause.javaClass.name)
                cause.stackTrace.take(256).forEach { appendLine("    at $it") }
            }
        }
        return record to (header + DiagnosticRedactor.text(stack))
    }
}
