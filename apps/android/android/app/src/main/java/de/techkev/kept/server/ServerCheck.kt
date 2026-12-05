package de.techkev.kept.server

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/** Prüft, ob unter einer Adresse ein erreichbarer Kept-Server antwortet. */
object ServerCheck {

    sealed interface Result {
        /** Kept antwortet; [hasUsers] = false heißt: Ersteinrichtung steht noch aus. */
        data class Ok(val hasUsers: Boolean) : Result
        data object UnknownHost : Result
        data class Unreachable(val detail: String) : Result
        data class Certificate(val detail: String) : Result
        /** Ein Proxy oder Gateway verlangt eine eigene Anmeldung (401/403). */
        data class Blocked(val code: Int) : Result
        data class HttpError(val code: Int) : Result
        data object NotKept : Result
    }

    suspend fun check(context: Context, baseUrl: String): Result = withContext(Dispatchers.IO) {
        val response = try {
            ServerHttp.request(context, "$baseUrl/api/setup/status")
        } catch (error: UnknownHostException) {
            return@withContext Result.UnknownHost
        } catch (error: SSLException) {
            return@withContext Result.Certificate(error.message ?: error.javaClass.simpleName)
        } catch (error: IOException) {
            return@withContext Result.Unreachable(error.message ?: error.javaClass.simpleName)
        }
        when {
            response.code == 401 || response.code == 403 -> Result.Blocked(response.code)
            !response.ok -> Result.HttpError(response.code)
            else -> {
                val json = runCatching { JSONObject(response.body) }.getOrNull()
                if (json == null || !json.has("hasUsers")) Result.NotKept
                else Result.Ok(json.optBoolean("hasUsers"))
            }
        }
    }
}
