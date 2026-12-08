package com.aegis.bastion.data

import com.aegis.bastion.model.ActionResponse
import com.aegis.bastion.model.DashboardResponse
import com.aegis.bastion.model.DrainRequest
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

    private data class Wired(val baseUrl: String, val api: ClusterApi)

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
            Retrofit.Builder()
                .baseUrl(base)
                .client(httpClient)
                .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
                .build()
                .create(ClusterApi::class.java)
        }.onSuccess {
            wired = Wired(base, it)
            configError = null
        }.onFailure {
            wired = null
            configError = "Base URL is not a valid http(s) URL"
        }
    }

    private suspend fun <T> call(block: suspend (ClusterApi) -> Response<T>): ApiResult<T> {
        val api = wired?.api ?: return ApiResult.ConfigError(configError ?: "Not configured")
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
                ApiResult.NetworkError("Timed out after 5s - is mgmt01 up on the tailnet?")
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

    /** Settings "Test connection": one request, report status verbatim. */
    suspend fun testConnection(settings: ConnectionSettings): ApiResult<DashboardResponse> {
        configure(settings)
        return dashboard()
    }
}
