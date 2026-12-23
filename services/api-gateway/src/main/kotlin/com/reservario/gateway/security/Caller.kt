package com.reservario.gateway.security

import com.reservario.gateway.web.GatewayException
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.security.AccessToken
import io.grpc.Metadata
import kotlinx.coroutines.reactor.ReactorContext
import kotlinx.coroutines.reactor.asCoroutineContext
import org.springframework.http.HttpStatus
import reactor.util.context.Context
import java.util.UUID
import kotlin.coroutines.coroutineContext

/**
 * What the current request knows about itself.
 *
 * Reactor's context rather than a thread local: a reactive request hops threads freely, so
 * anything stored per-thread would belong to whichever request happened to run there last.
 */
data class Caller(
    val token: AccessToken?,
    val rawToken: String?,
    val correlationId: UUID,
    val idempotencyKey: String?,
    /** They sent a token, and it is not one we believe any more. */
    val expired: Boolean = false,
) {
    val isAuthenticated: Boolean get() = token != null

    /** Metadata for the outbound call: the token is forwarded, never a header we invented. */
    fun metadata(): Metadata =
        Metadata().apply {
            rawToken?.let { put(CallContext.AUTH_HEADER, "Bearer $it") }
            put(CallContext.CORRELATION_HEADER, correlationId.toString())
            token?.displayName?.takeIf(String::isNotBlank)?.let {
                put(CallContext.ACTOR_HEADER, CallContext.encodeActor(it))
            }
            idempotencyKey?.let { put(CallContext.IDEMPOTENCY_HEADER, it) }
        }

    companion object {
        const val KEY = "reservario.caller"

        fun into(caller: Caller): Context = Context.of(KEY, caller)
    }
}

/** The caller for the request being handled, or an anonymous one on a public route. */
suspend fun currentCaller(): Caller {
    val context = coroutineContext[ReactorContext]?.context
    return context?.getOrDefault<Caller>(Caller.KEY, null)
        ?: Caller(null, null, UUID.randomUUID(), null)
}

suspend fun requireCaller(): AccessToken = currentCaller().token ?: throw signInFirst()

/**
 * For what a guest may do with or without an account.
 *
 * Somebody whose token has just run out is asked to renew it: carrying on without it would
 * make their booking nobody's.
 */
suspend fun callerOrGuest(): Caller = currentCaller().also { if (it.expired) throw signInFirst() }

private fun signInFirst() = GatewayException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Potrebna je prijava")

fun Context.withCaller(caller: Caller): Context = put(Caller.KEY, caller)

fun coroutineContextFor(caller: Caller) = Caller.into(caller).asCoroutineContext()
