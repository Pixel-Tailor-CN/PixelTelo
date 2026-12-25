package vip.mystery0.pixel.telo.data.diagnostics

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import vip.mystery0.pixel.telo.data.remote.DiagnosticReceipt
import vip.mystery0.pixel.telo.data.remote.OfficialDiagnosticApi
import java.io.IOException

/** 编辑和上传共用相同的 UTF-16 上限，末尾不能留下半个代理对。 */
internal fun String.limitDiagnosticNote(): String {
    val end = length.coerceAtMost(1000)
    return substring(0, if (end > 0 && this[end - 1].isHighSurrogate()) end - 1 else end)
}

enum class DiagnosticSource(val wire: String) { MANUAL("manual"), CRASH("crash"), INIT_ERROR("init_error") }

sealed interface UploadResult {
    data class Success(val receipt: DiagnosticReceipt, val replacements: Int, val saved: Boolean) : UploadResult
    data class Failure(val code: String, val retrySeconds: Long? = null) : UploadResult
}

class DiagnosticRepository(
    private val context: Context,
    private val api: OfficialDiagnosticApi,
) {
    suspend fun upload(note: String, crash: CrashRecord?, stack: String?): UploadResult = withContext(Dispatchers.IO) {
        val bundle = try {
            DiagnosticBundleCollector(context).collect(crash, stack, crash?.backend ?: AppCrashHandler.backendStatus())
        } catch (_: Exception) {
            return@withContext UploadResult.Failure("COLLECTION")
        }
        try {
            val source = if (crash == null) DiagnosticSource.MANUAL else DiagnosticSource.CRASH
            val values = DiagnosticState(context).deviceFields() + mapOf(
                "source" to source.wire,
                "exceptionType" to crash?.exceptionType.orEmpty(),
                "exceptionSummary" to crash?.exceptionSummary.orEmpty(),
                "userNote" to note.trim().limitDiagnosticNote(),
            )
            var replacements = bundle.replacements
            val safe = values.mapValues { (key, value) ->
                if (key == "source" || key == "appVersionCode" || key == "sdkInt") return@mapValues value
                value.lineSequence().joinToString("\n") {
                    val result = when (key) {
                        "buildFingerprint", "romDisplay", "appVersion", "androidVersion",
                        "deviceManufacturer", "deviceModel" -> DiagnosticRedactor.metadata(it)
                        else -> DiagnosticRedactor.redactLine(it)
                    }
                    replacements += result.replacements
                    result.text
                }
            }
            val text = "text/plain; charset=utf-8".toMediaType()
            val content = bundle.file.asRequestBody("application/zip".toMediaType())
            val response = api.upload(
                MultipartBody.Part.createFormData("file", bundle.file.name, content),
                safe.mapValues { it.value.toRequestBody(text) },
            )
            val receipt = response.body()
            if (response.code() != 201 || receipt == null || !receipt.feedbackCode.matches(Regex("[A-Za-z0-9]{8}"))) {
                val code = response.errorBody()?.use { body ->
                    runCatching {
                        val input = body.source()
                        val limit = OfficialDiagnosticApi.ERROR_LIMIT
                        if (body.contentLength() > limit || input.request(limit + 1)) null
                        else JSONObject(input.readUtf8()).getString("code")
                    }.getOrNull()
                }
                val failure = when (response.code()) {
                    429 -> "RATE_LIMITED"
                    413 -> "PAYLOAD_TOO_LARGE"
                    else -> when (code) {
                        "RATE_LIMITED", "PAYLOAD_TOO_LARGE", "INVALID_ARCHIVE", "INVALID_REQUEST",
                        "SERVICE_BUSY", "STORAGE_UNAVAILABLE", "DIAGNOSTIC_LOGS_DISABLED" -> code
                        else -> "INTERNAL_ERROR"
                    }
                }
                val retry = response.headers()["Retry-After"]?.toLongOrNull()?.takeIf { it > 0 }
                return@withContext UploadResult.Failure(failure, retry)
            }
            // 服务端已接收，历史写入失败不能诱导用户重复提交。
            val item = DiagnosticHistory(receipt.feedbackCode, source.wire, System.currentTimeMillis(),
                receipt.expiresAt, safe.getValue("exceptionType"), safe.getValue("userNote"))
            val saved = runCatching { DiagnosticLogStore.submitted(item, crash) }.isSuccess
            UploadResult.Success(receipt, replacements, saved)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            UploadResult.Failure("NETWORK")
        } catch (_: Exception) {
            UploadResult.Failure("INTERNAL_ERROR")
        } finally {
            bundle.file.delete()
        }
    }
}
