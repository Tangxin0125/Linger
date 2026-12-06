package com.linger.wear.data.network

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.ResponseBody
import java.util.UUID

data class NativePage(
    val items: List<JsonObject>,
    val total: Int?,
)

class NavidromeNativeClient(
    private val baseUrl: String,
    private val client: OkHttpClient,
    private val username: String,
    private val password: String,
    private val probeClient: OkHttpClient = client,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val loginMutex = Mutex()

    private data class Credentials(val token: String, val admin: Boolean?)
    @Volatile private var credentials: Credentials? = null

    val isAdmin: Boolean get() = credentials?.admin == true
    internal val hasAdminRole: Boolean get() = credentials?.admin != null

    val clientUniqueId: String =
        UUID.nameUUIDFromBytes("Linger-$baseUrl-$username".toByteArray()).toString()

    suspend fun login(): Boolean = withContext(Dispatchers.IO) {
        loginMutex.withLock {
            credentials != null || loginLocked(probeClient) != null
        }
    }

    private suspend fun loginLocked(http: OkHttpClient): Credentials? {
        val payload = buildJsonObject {
            put("username", username)
            put("password", password)
        }.toString()
        val request = Request.Builder()
            .url("$baseUrl/auth/login")
            .header("x-nd-client-unique-id", clientUniqueId)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val body = http.readResponse(request) {
            if (!it.isSuccessful) {
                val auth = it.code == 401 || it.code == 403
                throw ApiException(
                    if (auth) "Authentication failed" else "Login failed (HTTP ${it.code})",
                    authFailure = auth,
                )
            }
            parse(it.body, "login") as? JsonObject ?: throw ApiException("Unable to parse the login response")
        }
        val token = (body.string("token") ?: body.string("jwt"))?.takeIf(String::isNotBlank)
        return token?.let { Credentials(it, body.bool("admin")) }.also { credentials = it }
    }

    suspend fun page(
        endpoint: String,
        start: Int,
        end: Int,
        sort: String,
        order: String = "ASC",
        filters: Map<String, String> = emptyMap(),
    ): NativePage = withContext(Dispatchers.IO) {
        val builder = "$baseUrl/api/$endpoint".toHttpUrl().newBuilder()
            .addQueryParameter("_start", start.toString())
            .addQueryParameter("_end", end.toString())
            .addQueryParameter("_sort", sort)
            .addQueryParameter("_order", order)
        filters.forEach { (key, value) ->
            if (value.isNotBlank()) builder.addQueryParameter(key, value)
        }
        getList(builder.build())
    }

    suspend fun count(endpoint: String): Int? = page(endpoint, 0, 1, "id").total

    suspend fun playlistTracks(id: String): List<JsonObject> = withContext(Dispatchers.IO) {
        val url = "$baseUrl/api/playlist".toHttpUrl().newBuilder()
            .addPathSegment(id)
            .addPathSegment("tracks")
            .build()
        getList(url).items
    }

    private suspend fun getList(url: HttpUrl): NativePage {
        val initial = credentials ?: refreshCredentials(rejected = null)
        return requestList(url, initial)
            ?: requestList(url, refreshCredentials(rejected = initial))
            ?: throw ApiException("Library request failed (HTTP 401)", authFailure = true)
    }

    private suspend fun refreshCredentials(rejected: Credentials?): Credentials = loginMutex.withLock {
        val current = credentials
        if (current != null && current !== rejected) return@withLock current
        loginLocked(probeClient) ?: throw ApiException("Reauthentication failed", authFailure = true)
    }

    private suspend fun requestList(url: HttpUrl, auth: Credentials): NativePage? {
        val request = Request.Builder()
            .url(url)
            .header("x-nd-client-unique-id", clientUniqueId)
            .header("x-nd-authorization", "Bearer ${auth.token}")
            .get()
            .build()
        return client.readResponse(request) {
            if (it.code == 401) return@readResponse null
            if (!it.isSuccessful) {
                throw ApiException(
                    "Library request failed (HTTP ${it.code})",
                    authFailure = it.code == 403,
                    httpStatus = it.code,
                )
            }
            val items = when (val element = parse(it.body, "library")) {
                is JsonArray -> element
                is JsonObject -> (element["items"] ?: element["data"]) as? JsonArray
                else -> null
            } ?: throw ApiException("Invalid library response")
            val objects = items.map { row -> row as? JsonObject ?: throw ApiException("Invalid library row") }
            NativePage(objects, it.header("X-Total-Count")?.toIntOrNull())
        }
    }

    private fun parse(body: ResponseBody, kind: String): JsonElement = try {
        body.readJson(json)
    } catch (error: IllegalArgumentException) {
        throw ApiException("Unable to parse the $kind response", cause = error)
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
