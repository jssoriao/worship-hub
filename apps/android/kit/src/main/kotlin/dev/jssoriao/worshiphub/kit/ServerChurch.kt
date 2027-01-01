package dev.jssoriao.worshiphub.kit
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
/** Where the church the person chose while the server could not be told is kept (a church id, account level). */
interface PendingStore {
    fun read(): String?
    fun write(churchId: String?)
}
/** In memory: tests. */
class MemoryPendingStore(private var value: String? = null) : PendingStore {
    @Synchronized override fun read() = value
    @Synchronized override fun write(churchId: String?) {
        value = churchId
    }
}
/**
 * Keeps the server's active church in step with the church the person chose. A church chosen offline is only a wish here
 * ([wanted]); before any church request goes out, [ensure] tells the server. Concurrent callers share one attempt.
 */
class ServerChurch(private val store: PendingStore) {
    private val lock = ReentrantLock()
    @Volatile private var removal: ((String) -> Unit)? = null
    /** Told the church id when a request found out the person is no longer in it (every loader gets this the same way). */
    fun onRemoved(handler: ((String) -> Unit)?) {
        removal = handler
    }
    internal fun notifyRemoved(churchId: String) {
        removal?.invoke(churchId)
    }
    /** the church to put the server on, if the person chose one the server was not told about */
    val wanted: String? get() = store.read()
    fun want(churchId: String) = store.write(churchId)
    fun clear() = store.write(null)
    /**
     * Tells the server about the wanted church (nothing to do when there is none). One attempt at a time: callers that waited
     * find it done. Throws what `activate` throws; the wish stays.
     */
    fun ensure(activate: (String) -> Unit) {
        if (store.read() == null) return
        lock.withLock {
            while (true) {
                val id = store.read() ?: break
                activate(id)
                // a newer choice made meanwhile stays wanted (and is told next)
                if (store.read() == id) store.write(null)
            }
        }
    }
}
/**
 * Puts the server on the wanted church before any church request is sent: one gate for every request (the generated
 * client, the song files, the stems). Account calls pass. It sits in front of the token interceptor, so the renewed token
 * from `set-active` is on the held request.
 */
/**
 * How the gate refuses a request: an IOException (OkHttp turns any other exception thrown by an interceptor into a cancelled
 * call) that carries the [ApiError]. Whoever catches IOException uses [asApiError].
 */
class GateError(val error: ApiError) : IOException(error.message)
/** The app's error behind an IOException: the gate's refusal, else no network. */
fun IOException.asApiError(): ApiError = (this as? GateError)?.error ?: ApiError.Offline
class ChurchGate(
    private val server: ServerChurch,
    private val tokens: TokenStore,
    private val epoch: () -> Long = { 0L },
    private val endSession: (Long) -> Boolean = { tokens.save(null); true },
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (isAccountPath(request.url.encodedPath) || server.wanted == null) return chain.proceed(request)
        // the church whose activation this call made last: the one a refusal is about (the wish may have moved on meanwhile)
        var tried: String? = null
        val seen = epoch()
        try {
            server.ensure { id ->
                tried = id
                activate(id, chain, seen)
            }
        } catch (e: ApiError.NotInChurch) {
            tried?.let(server::notifyRemoved)
            throw GateError(e)
        } catch (e: ApiError) {
            throw GateError(e)
        } catch (_: IOException) {
            throw GateError(ApiError.ChurchNotSynced)
        }
        return chain.proceed(request)
    }
    private fun activate(churchId: String, chain: Interceptor.Chain, seen: Long) {
        val url = chain.request().url.newBuilder().encodedPath(SET_ACTIVE).query(null).build()
        val body = buildJsonObject { put("organizationId", churchId) }.toString().toRequestBody(JSON)
        val call = Request.Builder().url(url).header("Accept", "application/json").post(body).build()
        val response = try {
            chain.withConnectTimeout(NETWORK_WAIT, TimeUnit.SECONDS).withReadTimeout(NETWORK_WAIT, TimeUnit.SECONDS).proceed(call)
        } catch (e: IOException) {
            throw (e as? GateError)?.error ?: ApiError.ChurchNotSynced
        }
        response.use {
            val type = it.header("Content-Type")
            activeChurchAnswer(it.code, SessionVerdict.isJson(type), SessionVerdict.isOurs(type, it.peekBody(4096).string())) {
                if (endSession(seen)) ApiError.SignedOut else ApiError.Unreachable
            }
        }
    }
    companion object {
        private const val SET_ACTIVE = "/api/auth/organization/set-active"
        private val JSON = "application/json".toMediaType()
        /** How long a church switch or the session check waits for a network that accepts and never answers. */
        const val NETWORK_WAIT = 8
        private val OPEN_PATHS = setOf(
            "/api/auth/get-session", "/api/auth/organization/list", SET_ACTIVE, "/api/auth/sign-out", "/api/auth/app/request-code", "/api/auth/ok",
        )
        private val OPEN_PREFIXES = listOf("/api/auth/sign-in/", "/api/auth/email-otp/")
        /** The calls about the account, not a church. Anything else is gated (the safe default). */
        fun isAccountPath(path: String) = path in OPEN_PATHS || OPEN_PREFIXES.any { path.startsWith(it) }
        /** What a set-active answer means. Shared by the gate and `setActiveChurch`. */
        fun activeChurchAnswer(status: Int, json: Boolean, ourError: Boolean, ended: () -> ApiError) {
            when {
                status in 200..299 -> return
                status == 401 -> if (ourError) {
                    throw ended()
                } else {
                    throw ApiError.Unreachable
                }
                status == 400 || status == 403 || status == 404 -> throw if (json) ApiError.NotInChurch else ApiError.Unreachable
                else -> throw ApiError.Unreachable
            }
        }
    }
}
