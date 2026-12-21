package com.aegis.bastion.data

import com.aegis.bastion.model.ActionResponse
import com.aegis.bastion.model.DashboardResponse
import com.aegis.bastion.model.DrainRequest
import com.aegis.bastion.model.AlertsResponse
import com.aegis.bastion.model.AuditResponse
import com.aegis.bastion.model.HealthResponse
import com.aegis.bastion.model.HistoryResponse
import com.aegis.bastion.model.NodeDetail
import com.aegis.bastion.model.SwitchCounters
import com.aegis.bastion.model.JobDetail
import com.aegis.bastion.model.JobOutput
import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Response
import retrofit2.Retrofit
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.SSLException

/**
 * Single entry point to mgmt01. The OkHttp client is built once; only the
 * Retrofit instance is rebuilt when the operator changes the base URL, and the
 * Bearer token is swapped atomically inside the auth interceptor.
 */
class ClusterRepository {

    private val json = Json {
        ignoreUnknownKeys = true      // gateway may add fields; never break the screen
        coerceInputValues = true      // null into a non-null default -> use the default
        explicitNulls = false
        isLenient = true
    }

    private val token = AtomicReference("")

    private val authInterceptor = Interceptor { chain ->
        val builder = chain.request().newBuilder()
            .header("Accept", "application/json")
        token.get().takeIf { it.isNotBlank() }?.let {
            builder.header("Authorization", "Bearer $it")
        }
        chain.proceed(builder.build())
    }

    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS)
        .writeTimeout(5, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .addInterceptor(authInterceptor)
        .build()

    /** sacct over weeks of jobs, or a 256 KB output file, can take longer than a poll. */
    private val slowClient: OkHttpClient = httpClient.newBuilder()
        .readTimeout(25, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .build()

    private data class Wired(val baseUrl: String, val api: ClusterApi, val slowApi: ClusterApi)

    @Volatile private var wired: Wired? = null
    @Volatile private var configError: String? = null

    /** Called whenever connection settings change. Cheap when nothing moved. */
    fun configure(settings: ConnectionSettings) {
        token.set(settings.token)
        val base = settings.normalizedBaseUrl
        if (wired?.baseUrl == base && configError == null) return
        if (base.isBlank()) {
            wired = null
            configError = "No mgmt01 base URL set yet"
            return
        }
        runCatching {
            fun build(client: OkHttpClient): ClusterApi = Retrofit.Builder()
                .baseUrl(base)
                .client(client)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(ClusterApi::class.java)
            build(httpClient) to build(slowClient)
        }.onSuccess { (api, slowApi) ->
            wired = Wired(base, api, slowApi)
            configError = null
        }.onFailure {
            wired = null
            configError = "Base URL is not a valid http(s) URL"
        }
    }

    private suspend fun <T> call(
        slow: Boolean = false,
        block: suspend (ClusterApi) -> Response<T>,
    ): ApiResult<T> {
        val w = wired ?: return ApiResult.ConfigError(configError ?: "Not configured")
        val api = if (slow) w.slowApi else w.api
        return withContext(Dispatchers.IO) {
            try {
                val response = block(api)
                val body = response.body()
                when {
                    response.isSuccessful && body != null ->
                        ApiResult.Success(body, response.code())
                    response.isSuccessful ->
                        ApiResult.HttpError(response.code(), "empty response body")
                    else -> ApiResult.HttpError(
                        code = response.code(),
                        reason = response.message().ifBlank { "request rejected" },
                        body = runCatching { response.errorBody()?.string() }.getOrNull()
                            ?.take(300),
                    )
                }
            } catch (e: SocketTimeoutException) {
                ApiResult.NetworkError(
                    if (slow) "Timed out after 25s - sacct may be slow; try fewer days"
                    else "Timed out after 5s - is mgmt01 up on the tailnet?"
                )
            } catch (e: UnknownHostException) {
                ApiResult.NetworkError("Host not found - check MagicDNS or use the 100.x address")
            } catch (e: SSLException) {
                ApiResult.NetworkError("TLS error: ${e.message ?: "handshake failed"}")
            } catch (e: IOException) {
                ApiResult.NetworkError(e.message ?: "Network unreachable")
            } catch (e: Exception) {
                ApiResult.NetworkError(e.message ?: "Unexpected error")
            }
        }
    }

    suspend fun dashboard(): ApiResult<DashboardResponse> = call { it.dashboard() }

    suspend fun drain(node: String, reason: String): ApiResult<ActionResponse> =
        call { it.drain(node, DrainRequest(reason)) }

    suspend fun resume(node: String): ApiResult<ActionResponse> = call { it.resume(node) }

    suspend fun reboot(node: String): ApiResult<ActionResponse> = call { it.reboot(node) }

    suspend fun wake(node: String): ApiResult<ActionResponse> = call { it.wol(node) }

    suspend fun cancelJob(jobId: String): ApiResult<ActionResponse> = call { it.cancelJob(jobId) }

    suspend fun history(days: Int, state: String?, user: String?, limit: Int = 300): ApiResult<HistoryResponse> =
        call(slow = true) { it.history(days, state, user, limit) }

    suspend fun jobDetail(jobId: String): ApiResult<JobDetail> =
        call(slow = true) { it.jobDetail(jobId) }

    suspend fun jobOutput(jobId: String, stream: String, maxKb: Int): ApiResult<JobOutput> =
        call(slow = true) { it.jobOutput(jobId, stream, maxKb) }

    suspend fun alerts(): ApiResult<AlertsResponse> = call(slow = true) { it.alerts() }
    suspend fun health(): ApiResult<HealthResponse> = call(slow = true) { it.health() }
    suspend fun audit(limit: Int = 200): ApiResult<AuditResponse> = call { it.audit(limit) }
    suspend fun nodeDetail(name: String, minutes: Int): ApiResult<NodeDetail> =
        call(slow = true) { it.nodeDetail(name, minutes) }
    suspend fun switchCounters(): ApiResult<SwitchCounters> = call { it.switchCounters() }

    /** Settings "Test connection": one request, report status verbatim. */
    suspend fun testConnection(settings: ConnectionSettings): ApiResult<DashboardResponse> {
        configure(settings)
        return dashboard()
    }
}
