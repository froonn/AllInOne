package org.froonn.all_in_one.feature.status.data

import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.froonn.all_in_one.core.common.AppError
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.core.common.TimeProvider
import org.froonn.all_in_one.feature.status.model.VpsStatusSnapshot

interface VpsApiClient {
    suspend fun fetchStatus(baseUrl: String, bearerToken: String): AppResult<VpsStatusSnapshot>
    suspend fun restartService(baseUrl: String, bearerToken: String, serviceName: String): AppResult<Unit>
}

object VpsServiceNameValidator {
    private val safeServiceRegex = Regex("^[A-Za-z0-9@_.-]{1,64}$")

    fun isValid(serviceName: String): Boolean =
        safeServiceRegex.matches(serviceName) && !serviceName.startsWith("-") && ".." !in serviceName
}

class OkHttpVpsApiClient(
    private val timeProvider: TimeProvider,
    private val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .build(),
) : VpsApiClient {

    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun fetchStatus(
        baseUrl: String,
        bearerToken: String,
    ): AppResult<VpsStatusSnapshot> = withContext(Dispatchers.IO) {
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
            return@withContext AppResult.Failure(AppError.Validation("Invalid VPS endpoint URL"))
        }

        runCatching {
            val req = Request.Builder()
                .url("$cleanBase/status")
                .apply {
                    if (bearerToken.isNotBlank()) {
                        header("Authorization", "Bearer $bearerToken")
                    }
                }
                .get()
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    return@withContext AppResult.Failure(AppError.Network("VPS HTTP ${resp.code}"))
                }
                val body = resp.body?.string().orEmpty()
                val parsed = json.decodeFromString<VpsStatusSnapshot>(body)
                    .copy(updatedAtMillis = timeProvider.nowMillis())
                AppResult.Success(parsed)
            }
        }.getOrElse { ex ->
            AppResult.Failure(AppError.Network(ex.message ?: "VPS unreachable"))
        }
    }

    override suspend fun restartService(
        baseUrl: String,
        bearerToken: String,
        serviceName: String,
    ): AppResult<Unit> = withContext(Dispatchers.IO) {
        if (!VpsServiceNameValidator.isValid(serviceName)) {
            return@withContext AppResult.Failure(AppError.Validation("Invalid service name"))
        }
        val cleanBase = baseUrl.trim().trimEnd('/')
        if (!cleanBase.startsWith("http://") && !cleanBase.startsWith("https://")) {
            return@withContext AppResult.Failure(AppError.Validation("Invalid VPS endpoint URL"))
        }

        runCatching {
            val payload = buildJsonObject { put("service", serviceName) }.toString()
            val req = Request.Builder()
                .url("$cleanBase/restart")
                .apply {
                    if (bearerToken.isNotBlank()) {
                        header("Authorization", "Bearer $bearerToken")
                    }
                }
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()

            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    AppResult.Success(Unit)
                } else {
                    AppResult.Failure(AppError.Network("Restart failed: HTTP ${resp.code}"))
                }
            }
        }.getOrElse { ex ->
            AppResult.Failure(AppError.Network(ex.message ?: "VPS unreachable"))
        }
    }
}
