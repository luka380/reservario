package com.reservario.reservation.api

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.JwtVerifier
import org.springframework.stereotype.Component

@Component
class CallerResolver(
    private val verifier: JwtVerifier,
) {
    fun require(): AccessToken {
        val raw = CallContext.token() ?: throw DomainError.PermissionDenied("nedostaje pristupni token")
        return verifier.verify(raw)
    }

    /** Booking is open to guests without an account, so the caller is optional here. */
    fun optional(): AccessToken? = CallContext.token()?.let { runCatching { verifier.verify(it) }.getOrNull() }
}
