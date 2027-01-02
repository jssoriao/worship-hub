package dev.jssoriao.worshiphub.kit

import dev.jssoriao.worshiphub.api.apis.AuthApi
import dev.jssoriao.worshiphub.api.apis.ServicesApi
import dev.jssoriao.worshiphub.api.apis.SongsApi
import dev.jssoriao.worshiphub.api.infrastructure.ClientError
import dev.jssoriao.worshiphub.api.infrastructure.ClientException
import dev.jssoriao.worshiphub.api.infrastructure.ServerException
import dev.jssoriao.worshiphub.api.infrastructure.Serializer
import dev.jssoriao.worshiphub.api.models.RequestSignInCodeRequest
import dev.jssoriao.worshiphub.api.models.SignInWithCodeRequest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.time.OffsetDateTime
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

    /** Saves [token] only while the stored token is still [expected] (a renewal must not undo a sign-out or a new sign-in). True when saved. */
    fun replace(expected: String?, token: String?): Boolean = synchronized(this) {
        if (read() != expected) false else { save(token); true }
    }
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
        val sent = tokens.read()
        val request = sent?.let { chain.request().newBuilder().header("Authorization", "Bearer $it").build() } ?: chain.request()
        val response = chain.proceed(request)
        response.header(TOKEN_HEADER)?.takeIf { it.isNotEmpty() }?.let { tokens.replace(sent, it) }
        return response
    }

    companion object {
        const val TOKEN_HEADER = "set-auth-token"
    }
}

/**
 * The Worship Hub API as the app uses it: sign-in with an emailed code, churches, songs, services. Everything goes through
 * the client generated from contracts/openapi.json; this keeps the screens away from its generated names.
 *
 * Only a definite answer from our API that the session ended (a 401 in the API's JSON shape, or a session check that answers
 * `null`) signs the person out. Every other failure (no network, timeouts, DNS, TLS, 5xx, a captive portal's page, a body
 * that cannot be read) is [ApiError.Offline] or [ApiError.Unreachable]: the saved copy shows and the session stays.
 */
class WorshipHub(
    /** where the API is, without a trailing slash (song files are fetched from it directly) */
    val baseUrl: String = PRODUCTION,
    private val tokens: TokenStore,
    base: OkHttpClient = OkHttpClient(),
    pending: PendingStore = MemoryPendingStore(),
) {
    private val serverChurch = ServerChurch(pending)
    /**
     * Counts the sessions this client has had: bumped when the session is taken (Sign Out), when a sign-in starts and when the
     * server ends it. A request notes it before it goes out; an answer that arrives after it moved belongs to an older session
     * and must not end or change the newer one.
     */
    private val epochLock = Any()
    @Volatile private var epoch = 0L
    /** The session this request belongs to: note it before sending, hand it back with the answer. */
    fun sessionEpoch(): Long = epoch
    /** the HTTP client every call uses (song files too): the church gate first, then the session */
    val http: OkHttpClient = base.newBuilder()
        .addInterceptor(ChurchGate(serverChurch, tokens, { epoch }, ::endSessionIf))
        .addInterceptor(AuthInterceptor(tokens))
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
    /** the session check and the church switch give up after about 8 seconds */
    private val quick: OkHttpClient = http.newBuilder().callTimeout(ChurchGate.NETWORK_WAIT.toLong(), TimeUnit.SECONDS).build()
    /** Ending the session on the server: its own client, so it carries the old token explicitly and never a later sign-in's. */
    private val plain: OkHttpClient = base.newBuilder().callTimeout(10, TimeUnit.SECONDS).build()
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
        call({ status, error ->
            when {
                status == 400 -> ApiError.Refused(error ?: "Check the email address.")
                status == 429 -> ApiError.TooManyTries
                else -> null
            }
        }) {
            auth.requestSignInCode(RequestSignInCodeRequest(email))
        }
    }
    /** Redeems the code. The session token arrives in a header and is stored by the interceptor. */
    suspend fun signIn(email: String, code: String) {
        // a token left from an earlier session must not pass for the new one
        synchronized(epochLock) {
            epoch++
            tokens.save(null)
        }
        call({ status, _ ->
            when (status) {
                400, 401, 404 -> ApiError.WrongCode
                // refused before the code was checked (not a wrong code)
                403 -> ApiError.Unexpected(403)
                429 -> ApiError.TooManyTries
                else -> null
            }
        }, signsOut = false) {
            auth.signInWithCode(SignInWithCodeRequest(email, code))
        }
        if (!hasSession) throw ApiError.Unexpected(200)
    }
    /**
     * Who is signed in, or null when the server says the session ended (the token is then forgotten). Gives up after about 8
     * seconds. A refused, slow or unreadable answer throws [ApiError.Unreachable] or [ApiError.Offline] and keeps the session.
     */
    suspend fun account(): Account? {
        if (!hasSession) return null
        val seen = epoch
        val request = Request.Builder().url(apiUrl("api", "auth", "get-session")).get().build()
        val answer = try {
            send(request, client = quick, passed = setOf(401))
        } catch (_: ApiError.Refused) {
            // a 4xx with words is still not an answer about the session
            throw ApiError.Unreachable
        }
        if (answer.code == 401) {
            if (!answer.json) throw ApiError.Unreachable
            return endedOrStale(seen)
        }
        val text = answer.body.trim()
        if (text == "null") return endedOrStale(seen)
        return parseAccount(text) ?: throw ApiError.Unreachable
    }
    /**
     * Forgets the session here at once and returns the token it had, so the server can be told ([endOnServer]). Also forgets
     * the church the server was waiting to be told about.
     */
    fun takeSession(): String? = synchronized(epochLock) {
        epoch++
        val old = tokens.read()
        tokens.save(null)
        serverChurch.clear()
        old
    }
    /** Ends the session `oldToken` on the server: best effort, 10 seconds at most, with that token only (never a later sign-in's). */
    suspend fun endOnServer(oldToken: String?) {
        if (oldToken == null) return
        val request = Request.Builder()
            .url(apiUrl("api", "auth", "sign-out"))
            .header("Authorization", "Bearer $oldToken")
            .post("{}".toRequestBody(JSON_TYPE))
            .build()
        try {
            withContext(Dispatchers.IO) { plain.newCall(request).execute().close() }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // offline or already ended: it ends here anyway
        }
    }
    /** Forgets the session here and ends it on the server (best effort). */
    suspend fun signOut() = endOnServer(takeSession())
    // Churches
    suspend fun churches(): List<Church> = call { auth.listMyChurches() }.map { Church(it.id, it.name, it.slug) }
    /**
     * Makes `churchId` the session's church: every church call after this is about it. Gives up after about 8 seconds.
     * [ApiError.NotInChurch]: the person is no longer in that church.
     */
    suspend fun setActiveChurch(churchId: String) {
        val body = buildJsonObject { put("organizationId", churchId) }.toString().toRequestBody(JSON_TYPE)
        val request = Request.Builder().url(apiUrl("api", "auth", "organization", "set-active")).post(body).build()
        val seen = epoch
        val answer = send(request, client = quick, passed = setOf(400, 401, 403, 404, 429))
        ChurchGate.activeChurchAnswer(answer.code, answer.jsonType, answer.json) { signedOut(seen) }
    }
    /** The church the server must be put on before the next church request (null: none). */
    val wantedChurch: String? get() = serverChurch.wanted
    /** The person chose this church while the server could not be told: nothing church-related is asked until it is. */
    fun wantChurch(churchId: String) = serverChurch.want(churchId)
    /** The same, but only while the session is still the one `session` ([sessionEpoch]) noted: a late rollback never outlives Sign Out. */
    fun wantChurch(churchId: String, session: Long) = synchronized(epochLock) {
        if (session == epoch) serverChurch.want(churchId)
    }
    fun clearWantedChurch() = serverChurch.clear()
    /** The same, only while the session is still `session`. */
    fun clearWantedChurch(session: Long) = synchronized(epochLock) {
        if (session == epoch) serverChurch.clear()
    }
    /** Told the church id when a request found out the person is no longer in it. */
    fun onChurchRemoved(handler: ((String) -> Unit)?) = serverChurch.onRemoved(handler)
    /**
     * Tells the server about a church chosen offline. Throws [ApiError.ChurchNotSynced] (cannot reach), [ApiError.NotInChurch]
     * (removed) or [ApiError.SignedOut]. `reportRemoval`: also tells [onChurchRemoved] (a loader's call; the app's own start and
     * switch handle the answer themselves).
     */
    suspend fun ensureChurch(reportRemoval: Boolean = false) {
        var tried: String? = null
        try {
            withContext(Dispatchers.IO) {
                serverChurch.ensure { id ->
                    tried = id
                    runBlocking { setActiveChurch(id) }
                }
            }
        } catch (e: ApiError.NotInChurch) {
            if (reportRemoval) tried?.let(serverChurch::notifyRemoved)
            throw e
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            throw if (e is ApiError && !e.isUnreachable) e else ApiError.ChurchNotSynced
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
    // Planning services (editors and up). Hand-built requests: `time: null` must be sendable (it removes the time).
    /** The church's people by name, to pick who serves. Needs the right to plan ([ApiError.NotAllowedToPlan] otherwise). */
    suspend fun servicePeople(): List<ServicePerson> {
        val request = Request.Builder().url(apiUrl("api", "church", "services", "people")).get().build()
        val answer = planAnswer(request)
        val people = runCatching { (Json.parseToJsonElement(answer.body) as JsonObject)["people"] as JsonArray }.getOrNull() ?: throw ApiError.Unreachable
        return people.mapNotNull {
            val o = it as? JsonObject ?: return@mapNotNull null
            val id = (o["id"] as? JsonPrimitive)?.contentOrNull ?: return@mapNotNull null
            ServicePerson(id, (o["name"] as? JsonPrimitive)?.contentOrNull.orEmpty())
        }
    }
    /** Adds a service. The server refuses a second service at the same date and time (its words come back as [ApiError.Refused]). */
    suspend fun createService(details: ServiceDetails): Service {
        ServiceEditRules.problem(details)?.let { throw ApiError.Refused(it) }
        val body = buildJsonObject {
            put("date", details.date)
            details.time?.let { put("time", it) }
            ServiceEditRules.sent(details.title)?.let { put("title", it) }
            ServiceEditRules.sent(details.notes)?.let { put("notes", it) }
        }
        val request = Request.Builder().url(apiUrl("api", "church", "services")).post(body.toString().toRequestBody(JSON_TYPE)).build()
        return readService(planAnswer(request)) ?: throw ApiError.Unreachable
    }
    /** Changes the fields in `patch`; null when the service is gone. */
    suspend fun updateService(id: String, patch: ServicePatch): Service? {
        patch.date?.let { if (!ServiceEditRules.isRealDate(it)) throw ApiError.Refused("Pick a real date.") }
        if (patch.timeChanged) patch.time?.let { if (!ServiceEditRules.isTime(it)) throw ApiError.Refused("Use a time like 09:30.") }
        val body = buildJsonObject {
            patch.date?.let { put("date", it) }
            if (patch.timeChanged) put("time", patch.time?.let(::JsonPrimitive) ?: JsonNull)
            patch.title?.let { put("title", it) }
            patch.notes?.let { put("notes", it) }
        }
        val request = Request.Builder().url(apiUrl("api", "church", "services", id)).patch(body.toString().toRequestBody(JSON_TYPE)).build()
        return readService(planAnswer(request))
    }
    /** Replaces the whole list of lines (the order and the assignments); null when the service is gone. */
    suspend fun saveServiceItems(id: String, lines: List<ServiceLine>): Service? {
        ServiceEditRules.problem(lines)?.let { throw ApiError.Refused(it) }
        val body = buildJsonObject { put("items", ServiceEditRules.wire(lines)) }
        val request = Request.Builder().url(apiUrl("api", "church", "services", id, "items")).put(body.toString().toRequestBody(JSON_TYPE)).build()
        return readService(planAnswer(request))
    }
    /** A write's answer: 2xx, or the API's own 400/403/404/409 (404: the answer's body is empty of a service). */
    private suspend fun planAnswer(request: Request): Answer {
        val answer = send(request, passed = setOf(400, 403, 404, 409))
        if (answer.code in 200..299) return answer
        // a portal's page says nothing about the call
        if (!answer.json) throw ApiError.Unreachable
        return when (answer.code) {
            403 -> throw ApiError.NotAllowedToPlan
            404 -> answer
            else -> throw ApiError.Refused(errorText(answer.body) ?: "Something went wrong. Try again.")
        }
    }
    /** The service of a write's answer; null when the service is gone (404). */
    private fun readService(answer: Answer): Service? {
        if (answer.code == 404) return null
        return runCatching {
            val root = Json.parseToJsonElement(answer.body) as JsonObject
            service(Serializer.kotlinxSerializationJson.decodeFromJsonElement(ApiService.serializer(), root["service"]!!))
        }.getOrNull() ?: throw ApiError.Unreachable
    }

    // Editing charts

    /**
     * Whether the signed-in person may edit content (charts, lyrics) in the active church: the server answers for the
     * permission itself, no role names here. A refusal or an unknown church is "no"; a session that ended signs out.
     */
    suspend fun canEditContent(): Boolean = hasPermission("""{"permissions":{"content":["edit"]}}""")
    /**
     * Whether the person may plan services (editors and up) in the active church: the server's own table answers for their role.
     * A refusal or an unknown church is "no"; a session that ended signs out.
     */
    suspend fun canPlanServices(): Boolean = hasPermission("""{"permissions":{"service":["plan"]}}""")
    private suspend fun hasPermission(permissions: String): Boolean {
        val request = Request.Builder()
            .url(apiUrl("api", "auth", "organization", "has-permission"))
            .post(permissions.toRequestBody(JSON_TYPE))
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

    private class Answer(val code: Int, val body: String, val json: Boolean, val jsonType: Boolean = false)
    private fun apiUrl(vararg segments: String): HttpUrl =
        baseUrl.toHttpUrl().newBuilder().apply { segments.forEach(::addPathSegment) }.build()
    /**
     * Sends a request the generated client does not model, with the same answers as [call]: 2xx and the statuses in `passed`
     * come back; `words` gives a call's own message for a status; then 401 in the API's own JSON (signed out; any other 401
     * is a page from a portal or proxy: unreachable), 409, the server's message for a 4xx, and unreachable for everything else.
     * A caller that reads a 401 itself puts it in `passed`.
     */
    private suspend fun send(
        request: Request,
        client: OkHttpClient = http,
        passed: Set<Int> = emptySet(),
        words: (Int) -> String? = { null },
    ): Answer {
        val seen = epoch
        try {
            return withContext(Dispatchers.IO) {
                client.newCall(request).execute().use { response ->
                    val code = response.code
                    val text = response.body?.string().orEmpty()
                    val json = SessionVerdict.isOurs(response.header("Content-Type"), text)
                    if (response.isSuccessful || code in passed) return@withContext Answer(code, text, json, SessionVerdict.isJson(response.header("Content-Type")))
                    // a call's own words only for an answer that is the API's (a portal's 403 or 404 page says nothing about the call)
                    if (json || code == 413) words(code)?.let { throw ApiError.Refused(it) }
                    throw failure(code, json, text, seen)
                }
            }
        } catch (e: IOException) {
            throw e.asApiError()
        }
    }
    /**
     * Runs a generated call and turns its failures into [ApiError]: `special` names the answers a call has its own words
     * for; then 401 (the session ended: forgotten here too, only for the API's own JSON), 409 (no church), the server's own
     * message for a 4xx; everything else (5xx, 429, a body that cannot be read, a timeout) is unreachable, no network is offline.
     */
    private suspend fun <T> call(special: (Int, String?) -> Exception? = { _, _ -> null }, signsOut: Boolean = true, run: suspend () -> T): T {
        val seen = epoch
        try {
            return run()
        } catch (e: ClientException) {
            val response = e.response as? ClientError<*>
            val text = response?.body as? String
            val json = response?.headers.orEmpty().entries.any { (k, v) -> k.equals("content-type", ignoreCase = true) && v.any(SessionVerdict::isJson) } && SessionVerdict.isOurs("application/json", text)
            // a 404 only counts as the API's own answer ("deleted") when it is in the API's JSON shape: a portal's page is no answer
            if (json || e.statusCode != 404) special(e.statusCode, errorText(text))?.let { throw it }
            if (e.statusCode == 401 && !signsOut) throw if (json) ApiError.WrongCode else ApiError.Unreachable
            throw failure(e.statusCode, json, text.orEmpty(), seen)
        } catch (e: ServerException) {
            throw ApiError.Unreachable
        } catch (e: ApiError) {
            throw e
        } catch (e: IOException) {
            throw e.asApiError()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // a body that cannot be read (a page, garbage, a wrong shape)
            throw ApiError.Unreachable
        }
    }
    /** What a refused answer means for a call that has no words of its own for it. */
    private fun failure(status: Int, json: Boolean, body: String, seen: Long): ApiError = when {
        status == 401 -> if (json) signedOut(seen) else ApiError.Unreachable
        status == 409 -> ApiError.NoActiveChurch
        status >= 500 || status == 429 -> ApiError.Unreachable
        else -> errorText(body)?.takeIf { json }?.let { ApiError.Refused(it) } ?: ApiError.Unreachable
    }
    /** What a song file answer that is not 200 means: signed out (our JSON 401), no church, unreachable, or a plain refusal. */
    internal fun fileFailure(status: Int, contentType: String?, body: String?, seen: Long = epoch): ApiError = when {
        status == 401 -> if (SessionVerdict.isOurs(contentType, body)) signedOut(seen) else ApiError.Unreachable
        status == 409 -> ApiError.NoActiveChurch
        status >= 500 || status == 429 -> ApiError.Unreachable
        else -> ApiError.Unexpected(status)
    }

    /**
     * The session a request noted (`seen`) ended on the server: forget it here too. An answer about an older session (Sign Out
     * or a new sign-in came meanwhile) changes nothing and only counts as no answer.
     */
    private fun signedOut(seen: Long): ApiError = if (endSessionIf(seen)) ApiError.SignedOut else ApiError.Unreachable
    private fun endSessionIf(seen: Long): Boolean = synchronized(epochLock) {
        if (epoch != seen) return@synchronized false
        epoch++
        tokens.save(null)
        true
    }
    private fun endedOrStale(seen: Long): Account? = if (endSessionIf(seen)) null else throw ApiError.Unreachable

    companion object {
        /** The live site. */
        const val PRODUCTION = "https://worshiphub.jssoriao.dev"

        /** Today on this device's calendar, "2027-01-03". */
        fun today(now: LocalDate = LocalDate.now()): String = now.toString()

        private val JSON_TYPE = "application/json".toMediaType()
        private val TEXT_TYPE = "text/plain; charset=utf-8".toMediaType()


        private fun errorText(body: String?): String? {
            if (body == null) return null
            val json = runCatching { Json.parseToJsonElement(body) as? JsonObject }.getOrNull() ?: return null
            return (json["error"] as? JsonPrimitive)?.takeIf { it.isString }?.content
        }

        /** The session answer as an [Account], or null when it is not the shape the API gives. */
        internal fun parseAccount(text: String): Account? = runCatching {
            val root = Json.parseToJsonElement(text) as JsonObject
            val session = root["session"] as JsonObject
            val user = root["user"] as JsonObject
            fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val expires = session.str("expiresAt")?.let { runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull() }
            Account(user.str("id")!!, user.str("name").orEmpty(), user.str("email")!!, session.str("activeOrganizationId"), expires)
        }.getOrNull()
        private fun service(s: ApiService) = Service(
            s.id, s.date, s.time, s.title, s.notes,
            s.items.map { i ->
                ServiceItem(
                    i.id,
                    ServiceItem.Kind.entries.firstOrNull { it.name.equals(i.kind.value, ignoreCase = true) } ?: ServiceItem.Kind.Item,
                    i.songId, i.title, i.key, i.songKey, i.archived, i.notes,
                    i.links.map { ServiceItem.Link(it.url, it.label) },
                    i.people.map { it.name },
                    i.people.map { it.userId },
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
