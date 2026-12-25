package vip.mystery0.pixel.telo.data.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.RequestBody
import okio.BufferedSink
import retrofit2.Response
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import retrofit2.http.Multipart
import retrofit2.http.POST
import retrofit2.http.Part
import retrofit2.http.PartMap
import vip.mystery0.pixel.telo.di.OFFICIAL_BASE_URL
import java.util.concurrent.TimeUnit

@Serializable
data class DiagnosticReceipt(val feedbackCode: String, val expiresAt: String, val sizeBytes: Long, val sha256: String)

interface OfficialDiagnosticApi {
    @Multipart
    @POST("api/v1/diagnostic-logs")
    suspend fun upload(
        @Part file: MultipartBody.Part,
        @PartMap fields: Map<String, @JvmSuppressWildcards RequestBody>,
    ): Response<DiagnosticReceipt>

    companion object {
        const val ERROR_LIMIT = 4096L
        private val json = Json { ignoreUnknownKeys = true }

        fun client() = OkHttpClient.Builder()
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            // 整个 Multipart 标为一次性，禁用 503 Retry-After: 0 等隐式重发。
            .addInterceptor { chain ->
                val request = chain.request()
                val content = requireNotNull(request.body)
                val once = object : RequestBody() {
                    override fun contentType() = content.contentType()
                    override fun contentLength() = content.contentLength()
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) = content.writeTo(sink)
                }
                val response = chain.proceed(request.newBuilder().post(once).build())
                // Retrofit 在交给 Repository 前会缓冲整个错误体，先限制交给它的字节数。
                if (response.isSuccessful) response else response.use {
                    it.newBuilder().body(it.peekBody(ERROR_LIMIT)).build()
                }
            }
            .callTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .build()

        fun retrofit(client: OkHttpClient): Retrofit = Retrofit.Builder()
            .baseUrl(OFFICIAL_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
    }
}
