package org.froonn.all_in_one.feature.metro.data

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.froonn.all_in_one.core.common.AppError
import org.froonn.all_in_one.core.common.AppResult
import org.froonn.all_in_one.core.common.DispatcherProvider
import org.froonn.all_in_one.feature.metro.model.MetroLanguage
import org.froonn.all_in_one.feature.metro.model.ParsedMetroResponse

interface MetroApiClient {
    suspend fun fetchCardInfo(
        cardNumber: String,
        language: MetroLanguage,
    ): AppResult<ParsedMetroResponse>
}

class OkHttpMetroApiClient(
    private val dispatchers: DispatcherProvider,
    private val httpClient: OkHttpClient = defaultHttpClient(),
) : MetroApiClient {

    override suspend fun fetchCardInfo(
        cardNumber: String,
        language: MetroLanguage,
    ): AppResult<ParsedMetroResponse> = withContext(dispatchers.io) {
        val digits = cardNumber.filter { it.isDigit() }
        if (digits.length != 16) {
            return@withContext AppResult.Failure(
                AppError.Validation("Номер карты должен содержать ровно 16 цифр."),
            )
        }

        val formBody = FormBody.Builder()
            .add("FILTER[UF_NUMBER]", "%$digits%")
            .add("language", language.apiValue)
            .build()

        val request = Request.Builder()
            .url(ENDPOINT_URL)
            .post(formBody)
            .header("User-Agent", "Mozilla/5.0")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Referer", "https://metropoliten.by/")
            .header("Origin", "https://metropoliten.by")
            .build()

        try {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    return@withContext AppResult.Failure(
                        AppError.Network("metropoliten.by вернул HTTP ${response.code}"),
                    )
                }
                val body = response.body?.string().orEmpty()
                AppResult.Success(MetroHtmlParser.parse(body))
            }
        } catch (io: IOException) {
            AppResult.Failure(
                AppError.Network(
                    message = "Нет доступа к metropoliten.by — проверьте интернет или VPN",
                    cause = io,
                ),
            )
        } catch (t: Throwable) {
            AppResult.Failure(AppError.Unexpected(t.message ?: "Ошибка запроса к metropoliten.by", t))
        }
    }

    companion object {
        const val ENDPOINT_URL =
            "https://metropoliten.by/local/components/vosko/application/templates/.default/ajax/application.php"

        fun defaultHttpClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }
}
