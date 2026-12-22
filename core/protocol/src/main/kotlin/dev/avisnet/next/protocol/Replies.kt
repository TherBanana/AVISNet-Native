package dev.avisnet.next.protocol

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject

/**
 * A protocol-level failure reported by the server or detected in its reply
 * (docs/api/00-overview.md, sec. 5). [message] is the server's `Error` text (`null` when absent
 * or blank), an application message meant to be shown to the user. [Malformed] messages are fixed
 * strings that never embed response content (login replies carry secrets in `Warning`).
 *
 * [Server], [CredentialsRejected] and [Application] carry server application text: pipe-separated
 * strings may contain a section, a donor number or a date. Show them, but do not log them in
 * release builds. (A login-level text is kept on purpose: it tells "PIN expired" from "account
 * blocked", see docs/api/99-open-questions.md, A5.)
 */
sealed interface ProtocolError {
    val message: String?

    /** Base level failure (`BaseOR` / `BaseOperationReply`): generic server error. */
    data class Server(override val message: String?) : ProtocolError

    /** Login level failure (`LoginOR` / `LoginOperationReply`): credentials or timestamp rejected. */
    data class CredentialsRejected(override val message: String?) : ProtocolError

    /** Method level failure (`MethodOR` / inner `OperationReply`): application error. */
    data class Application(override val message: String?) : ProtocolError

    /** The reply does not have the expected shape. */
    data class Malformed(override val message: String?) : ProtocolError
}

/**
 * Thrown for any [ProtocolError]; [message] is exactly the error text, or a fixed fallback when null.
 * For [ProtocolError.Server], [ProtocolError.CredentialsRejected] and [ProtocolError.Application]
 * that text comes from the server and may hold personal data (see [ProtocolError]): do not log it
 * in release builds.
 */
class ProtocolException(val error: ProtocolError) : Exception(error.message ?: FALLBACK_MESSAGE) {
    private companion object {
        const val FALLBACK_MESSAGE = "Protocol error"
    }
}

/**
 * Reply of a dialect B call. [toString] deliberately omits [warning]: login replies carry the
 * salted password there.
 */
data class SimpleReply(val ok: Boolean, val error: String?, val warning: String?) {
    override fun toString() =
        "SimpleReply(ok=$ok, hasError=${error != null}, hasWarning=${warning != null})"
}

/** Interprets already unwrapped ([Asmx.unwrap]) replies of dialects B, C and D. */
object Replies {
    /**
     * Dialect B: reads `OperationOK`, `Error` and `Warning`. Does not throw when `ok` is false:
     * the caller decides.
     *
     * @throws ProtocolException ([ProtocolError.Malformed]) if [d] is not an object.
     */
    fun simple(d: JsonElement): SimpleReply {
        val o = d as? JsonObject ?: throw malformedReply("reply is not an object")
        return SimpleReply(ok = o.isOperationOk(), error = o.errorText(), warning = o.text("Warning"))
    }

    /**
     * Dialect C: checks `BaseOR`, `LoginOR`, `MethodOR` in that order and returns [d] if all
     * present ones have `OperationOK == true`.
     *
     * @throws ProtocolException `Server`, `CredentialsRejected` or `Application` for the first
     * failing level; `Malformed` if [d] is not an object or holds none of the three.
     */
    fun custom(d: JsonElement): JsonObject {
        val root = d as? JsonObject ?: throw malformedReply("reply is not an object")
        val levels = listOf<Pair<String, (String?) -> ProtocolError>>(
            "BaseOR" to ProtocolError::Server,
            "LoginOR" to ProtocolError::CredentialsRejected,
            "MethodOR" to ProtocolError::Application,
        ).mapNotNull { (key, error) ->
            // JSON null counts as absent (legacy `isValued`, caleidolib.js:543).
            root[key]?.takeIf { it !is JsonNull }?.let { it to error }
        }
        if (levels.isEmpty()) throw malformedReply("reply has no BaseOR, LoginOR or MethodOR")

        for ((element, error) in levels) {
            val level = element as? JsonObject ?: throw malformedReply("reply level is not an object")
            if (!level.isOperationOk()) throw ProtocolException(error(level.errorText()))
        }
        return root
    }

    /**
     * Dialect D: checks `BaseOperationReply`, `LoginOperationReply` and the optional inner
     * `OperationReply.OperationReply`, then returns `OperationReply.Result` (`JsonNull` if absent).
     *
     * @throws ProtocolException `Server`, `CredentialsRejected` or `Application` for the first
     * failing level; `Malformed` if the envelope parts are missing or not objects.
     */
    fun entity(d: JsonElement): JsonElement {
        val root = d as? JsonObject ?: throw malformedReply("reply is not an object")
        // Evaluated lazily and in order, like the legacy client (caleidorm.js:60-75): a failing
        // level wins even when the later parts are null/absent (ASMX often serializes them as null).
        val base = root.level("BaseOperationReply")
        if (!base.isOperationOk()) throw ProtocolException(ProtocolError.Server(base.errorText()))
        val login = root.level("LoginOperationReply")
        if (!login.isOperationOk()) throw ProtocolException(ProtocolError.CredentialsRejected(login.errorText()))
        val outer = root.level("OperationReply")
        val inner = outer["OperationReply"]
        if (inner != null && inner !is JsonNull) {
            val innerObject = inner as? JsonObject ?: throw malformedReply("inner operation reply is not an object")
            if (!innerObject.isOperationOk()) throw ProtocolException(ProtocolError.Application(innerObject.errorText()))
        }
        return outer["Result"] ?: JsonNull
    }

    private fun JsonObject.level(key: String): JsonObject =
        this[key] as? JsonObject ?: throw malformedReply("reply is missing an expected object")
}
