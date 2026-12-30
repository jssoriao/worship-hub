package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.api.apis.AuthApi
import dev.jssoriao.worshiphub.api.apis.ServicesApi
import dev.jssoriao.worshiphub.api.apis.SongsApi
import dev.jssoriao.worshiphub.api.infrastructure.ClientError
import dev.jssoriao.worshiphub.api.infrastructure.ClientException
import dev.jssoriao.worshiphub.api.infrastructure.ServerError
import dev.jssoriao.worshiphub.api.infrastructure.ServerException
import dev.jssoriao.worshiphub.api.infrastructure.Serializer
import dev.jssoriao.worshiphub.api.infrastructure.Success
import dev.jssoriao.worshiphub.api.models.GetSession200Response
import dev.jssoriao.worshiphub.api.models.RequestSignInCodeRequest
import dev.jssoriao.worshiphub.api.models.SetActiveChurchRequest
import dev.jssoriao.worshiphub.api.models.SignInWithCodeRequest
import dev.jssoriao.worshiphub.api.models.SignOutRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import dev.jssoriao.worshiphub.music.ChartFile
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Response
import java.io.IOException
import java.time.LocalDate
import java.util.concurrent.TimeUnit
import dev.jssoriao.worshiphub.api.models.Service as ApiService

/** Where the session token lives between launches. The token is the session: whoever has it is signed in. */
interface TokenStore {
    fun read(): String?

    /** null forgets the token (signed out). */
    fun save(token: String?)
}

/** A token kept in memory only: tests. */
class MemoryTokenStore(private var token: String? = null) : TokenStore {
    @Synchronized override fun read() = token

    @Synchronized override fun save(token: String?) {
        this.token = token
    }
}

/**
 * Sends the session token as `Authorization: Bearer <token>`, and keeps the one the server hands back in `set-auth-token`
 * (at sign-in, and again when the session is renewed or the church is switched).
 */
class AuthInterceptor(private val tokens: TokenStore) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = tokens.read()?.let { chain.request().newBuilder().header("Authorization", "Bearer $it").build() } ?: chain.request()
        val response = chain.proceed(request)
        response.header(TOKEN_HEADER)?.takeIf { it.isNotEmpty() }?.let(tokens::save)
        return response
    }

    companion object {
        const val TOKEN_HEADER = "set-auth-token"
    }
}

/**
 * The Worship Hub API as the app uses it: sign-in with an emailed code, churches, songs, services. Everything goes through
 * the client generated from contracts/openapi.json; this keeps the screens away from its generated names.
 */
class WorshipHub(
    /** where the API is, without a trailing slash (song files are fetched from it directly) */
    val baseUrl: String = PRODUCTION,
    private val tokens: TokenStore,
    base: OkHttpClient = OkHttpClient(),
) {
    /** the HTTP client every call uses (song files too): it carries the session */
    val http: OkHttpClient = base.newBuilder()
        .addInterceptor(AuthInterceptor(tokens))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    init {
        omitNulls
    }

    private val auth = AuthApi(baseUrl, http)
    private val songsApi = SongsApi(baseUrl, http)
    private val servicesApi = ServicesApi(baseUrl, http)

    /** A song file's address (`stems/manifest.json`, `chart.pro`, `analysis.json`): plain HTTP, so ETags and Range work. */
    fun songFileUrl(songId: String, path: String): String {
        DeviceId.refuseNetwork(songId)
        return "$baseUrl/api/songs/$songId/$path"
    }

    /** A token is stored. It may still have ended on the server: `account()` says for sure. */
    val hasSession: Boolean get() = tokens.read() != null

    // Sign-in

    /** Emails a 6-digit code. The answer is the same whether or not the address is on a team list. */
    suspend fun requestCode(email: String) {
        call({ status, error -> if (status == 400) ApiError.Refused(error ?: "Check the email address.") else null }) {
            auth.requestSignInCode(RequestSignInCodeRequest(email))
        }
    }

    /** Redeems the code. The session token arrives in a header and is stored by the interceptor. */
    suspend fun signIn(email: String, code: String) {
        // a token left from an earlier session must not pass for the new one
        tokens.save(null)
        call({ status, _ ->
            when (status) {
                400, 401, 404 -> ApiError.WrongCode
                // refused before the code was checked (not a wrong code)
                403 -> ApiError.Unexpected(403)
                else -> null
            }
        }, signsOut = false) {
            auth.signInWithCode(SignInWithCodeRequest(email, code))
        }
        if (!hasSession) throw ApiError.Unexpected(200)
    }

    /** Who is signed in, or null when the stored session no longer works (the token is then forgotten). */
    suspend fun account(): Account? {
        if (!hasSession) return null
        // the server answers `null` for a session that has ended, which the generated getSession() cannot return
        val answer = call { auth.getSessionWithHttpInfo(null, null) }
        if (answer is ClientError<*>) {
            when (answer.statusCode) {
                401 -> return null.also { tokens.save(null) }
                429 -> throw ApiError.TooManyTries
                else -> throw ApiError.Unexpected(answer.statusCode)
            }
        }
        if (answer is ServerError<*>) throw ApiError.Unexpected(answer.statusCode)
        val found = (answer as? Success<*>)?.data as? GetSession200Response
        if (found == null) {
            tokens.save(null)
            return null
        }
        return Account(found.user.id, found.user.name, found.user.email, found.session.activeOrganizationId)
    }

    /** Forgets the session here and ends it on the server (best effort: offline, it just ends here). */
    suspend fun signOut() {
        try {
            auth.signOut(SignOutRequest())
        } catch (_: Exception) {
            // offline or already ended: it ends here anyway
        }
        tokens.save(null)
    }

    // Churches

    suspend fun churches(): List<Church> = call { auth.listMyChurches() }.map { Church(it.id, it.name, it.slug) }

    /** Makes `churchId` the session's church: every church call after this is about it. */
    suspend fun setActiveChurch(churchId: String) {
        call({ status, _ -> if (status in setOf(400, 403, 404)) ApiError.Refused("You're not in that church.") else null }) {
            auth.setActiveChurch(SetActiveChurchRequest(churchId))
        }
    }

    // Songs

    /** The active church's songs that are not archived, by title. */
    suspend fun songs(): List<Song> = call { songsApi.listSongs() }.map {
        Song(it.id, it.title, it.artist, it.key, it.bpm, it.meter?.toInt(), it.stems)
    }

    // Services

    /** The church's services, newest first. */
    suspend fun services(): List<ServiceSummary> = call { servicesApi.listServices() }.services.map {
        ServiceSummary(it.id, it.date, it.time, it.title, it.notes, it.songs.toInt())
    }

    /** A service with its lines, in order; null when it was deleted. */
    suspend fun service(id: String): Service? = try {
        call({ status, _ -> if (status == 404) NotFound else null }) { servicesApi.getService(id) }.service.let(::service)
    } catch (_: NotFound) {
        null
    }

    /** The first service on or after `from` (today by default), with its lines; null when there is none. */
    suspend fun nextService(from: String = today()): Service? = call { servicesApi.getNextService(from) }.service?.let(::service)

    private object NotFound : Exception()

    // Editing charts

    /**
     * Whether the signed-in person may edit content (charts, lyrics) in the active church: the server answers for the
     * permission itself, no role names here. A refusal or an unknown church is "no"; a session that ended signs out.
     */
    suspend fun canEditContent(): Boolean {
        val request = Request.Builder()
            .url(apiUrl("api", "auth", "organization", "has-permission"))
            .post("""{"permissions":{"content":["edit"]}}""".toRequestBody(JSON_TYPE))
            .build()
        val answer = send(request, passed = setOf(400, 403, 404))
        if (answer.code != 200) return false
        val success = runCatching { (Json.parseToJsonElement(answer.body) as? JsonObject)?.get("success") as? JsonPrimitive }.getOrNull()
        return success?.booleanOrNull == true
    }

    /** Replaces the song's `chart.pro` in the active church (editors and up). */
    suspend fun saveChart(songId: String, text: String) {
        DeviceId.refuseNetwork(songId)
        val body = text.toByteArray()
        if (body.size > ChartFile.CHURCH_MAX) throw ApiError.Refused("This chart is too long.")
        val request = Request.Builder()
            .url(apiUrl("api", "songs", songId, "chart.pro"))
            .put(body.toRequestBody(TEXT_TYPE))
            .build()
        send(request, words = { status ->
            when (status) {
                403 -> "Only editors can change charts."
                404 -> "This song is no longer in the church."
                413 -> "This chart is too long."
                else -> null
            }
        })
    }

    private class Answer(val code: Int, val body: String)

    private fun apiUrl(vararg segments: String): HttpUrl =
        baseUrl.toHttpUrl().newBuilder().apply { segments.forEach(::addPathSegment) }.build()

    /**
     * Sends a request the generated client does not model, with the same answers as [call]: 2xx and the statuses in `passed`
     * come back; `words` gives a call's own message for a status; then 401 (signed out), 409, 429, the server's message.
     */
    private suspend fun send(request: Request, passed: Set<Int> = emptySet(), words: (Int) -> String? = { null }): Answer {
        try {
            return withContext(Dispatchers.IO) {
                http.newCall(request).execute().use { response ->
                    val code = response.code
                    val text = response.body?.string().orEmpty()
                    if (response.isSuccessful || code in passed) return@withContext Answer(code, text)
                    words(code)?.let { throw ApiError.Refused(it) }
                    throw when (code) {
                        401 -> signedOut()
                        409 -> ApiError.NoActiveChurch
                        429 -> ApiError.TooManyTries
                        else -> errorText(text)?.let { ApiError.Refused(it) } ?: ApiError.Unexpected(code)
                    }
                }
            }
        } catch (_: IOException) {
            throw ApiError.Offline
        }
    }

    /**
     * Runs a generated call and turns its failures into [ApiError]: `special` names the answers a call has its own words
     * for; then 401 (the session ended: forgotten here too), 409 (no church), 429, the server's own message, no network.
     */
    private suspend fun <T> call(special: (Int, String?) -> Exception? = { _, _ -> null }, signsOut: Boolean = true, run: suspend () -> T): T {
        try {
            return run()
        } catch (e: ClientException) {
            val error = errorText(e)
            special(e.statusCode, error)?.let { throw it }
            throw when (e.statusCode) {
                401 -> if (signsOut) signedOut() else ApiError.WrongCode
                409 -> ApiError.NoActiveChurch
                429 -> ApiError.TooManyTries
                else -> error?.let { ApiError.Refused(it) } ?: ApiError.Unexpected(e.statusCode)
            }
        } catch (e: ServerException) {
            throw ApiError.Unexpected(e.statusCode)
        } catch (_: IOException) {
            throw ApiError.Offline
        }
    }

    /** A song file answered 401: the session ended, forget it here too. */
    internal fun sessionEnded(): ApiError = signedOut()

    /** The session ended on the server: forget it here too. */
    private fun signedOut(): ApiError {
        tokens.save(null)
        return ApiError.SignedOut
    }

    companion object {
        /** The live site. */
        const val PRODUCTION = "https://worshiphub.jssoriao.dev"

        /** Today on this device's calendar, "2027-01-03". */
        fun today(now: LocalDate = LocalDate.now()): String = now.toString()

        private val JSON_TYPE = "application/json".toMediaType()
        private val TEXT_TYPE = "text/plain; charset=utf-8".toMediaType()

        private fun errorText(e: ClientException): String? = errorText((e.response as? ClientError<*>)?.body as? String)

        private fun errorText(body: String?): String? {
            if (body == null) return null
            val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            return (json["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }

        private fun service(s: ApiService) = Service(
            s.id, s.date, s.time, s.title, s.notes,
            s.items.map { i ->
                ServiceItem(
                    i.id,
                    ServiceItem.Kind.entries.firstOrNull { it.name.equals(i.kind.value, ignoreCase = true) } ?: ServiceItem.Kind.Item,
                    i.songId, i.title, i.key, i.songKey, i.archived, i.notes,
                    i.links.map { ServiceItem.Link(it.url, it.label) },
                    i.people.map { it.name },
                )
            },
        )
    }
}

/**
 * Requests leave out fields that are null instead of sending `null`: the server refuses a null where a field is optional
 * (set-active with `"organizationSlug": null` is a 400). Set once, before the generated client's first request.
 */
private val omitNulls: Unit by lazy {
    try {
        Serializer.kotlinxSerializationJsonConfiguration = { explicitNulls = false }
    } catch (_: IllegalStateException) {
        // already in use: it was set before
    }
}
