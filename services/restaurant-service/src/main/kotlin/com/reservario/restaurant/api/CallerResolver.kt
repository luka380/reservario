package com.reservario.restaurant.api

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.JwtVerifier
import org.springframework.stereotype.Component

/** Turns the bearer token on the call into a verified caller, or refuses. */
@Component
class CallerResolver(
    private val verifier: JwtVerifier,
) {
    /** Who is asking, when they say so. A token that is there still has to be good. */
    fun orNull(): AccessToken? = CallContext.token()?.let(verifier::verify)

    fun require(): AccessToken {
        val raw = CallContext.token() ?: throw DomainError.Unauthenticated("Nedostaje pristupni token")
        return verifier.verify(raw)
    }
}
