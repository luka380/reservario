package com.reservario.gateway.web

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.AuthTokens
import com.reservario.contracts.identity.v1.AuthenticateRequest
import com.reservario.contracts.identity.v1.ChangePasswordRequest
import com.reservario.contracts.identity.v1.RefreshRequest
import com.reservario.contracts.identity.v1.RegisterCustomerRequest
import com.reservario.contracts.identity.v1.RequestEmailChangeRequest
import com.reservario.contracts.identity.v1.RequestPasswordResetRequest
import com.reservario.contracts.identity.v1.ResetPasswordRequest
import com.reservario.contracts.identity.v1.RevokeRequest
import com.reservario.contracts.identity.v1.UpdateProfileRequest
import com.reservario.contracts.identity.v1.UserProfile
import com.reservario.contracts.identity.v1.VerifyEmailRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.ClientAddress
import com.reservario.gateway.security.EndedSessions
import com.reservario.gateway.security.currentCaller
import com.reservario.gateway.security.requireCaller
import kotlinx.coroutines.reactor.awaitSingle
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseCookie
import org.springframework.http.ResponseEntity
import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.http.server.reactive.ServerHttpResponse
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Duration

data class RegisterBody(
    val email: String,
    val password: String,
    val displayName: String,
    val phone: String? = null,
)

data class LoginBody(
    val email: String,
    val password: String,
)

/** [attemptId] is the same when a page asks again because it never saw the answer. */
data class RefreshBody(
    val attemptId: String? = null,
)

/**
 * What a sign-in answers with. The refresh token is not in it: it goes back as an httpOnly cookie,
 * out of reach of the page's scripts.
 *
 * The profile is written with the same protobuf mapping as every other answer, so the client reads
 * one definition of a user.
 */
data class SessionView(
    val accessToken: String,
    val expiresInSeconds: Int,
    val profile: JsonNode,
)

@RestController
@RequestMapping("/api/auth")
class AuthController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val mapper: ObjectMapper,
    private val addresses: ClientAddress,
    private val endedSessions: EndedSessions,
) {
    @PostMapping("/register")
    @ResponseStatus(HttpStatus.CREATED)
    suspend fun register(
        @RequestBody body: RegisterBody,
        response: ServerHttpResponse,
    ): SessionView {
        val tokens =
            clients.identityService.registerCustomer(
                RegisterCustomerRequest
                    .newBuilder()
                    .setEmail(body.email)
                    .setPassword(body.password)
                    .setDisplayName(body.displayName)
                    .setPhone(body.phone.orEmpty())
                    .build(),
                currentCaller().metadata(),
            )
        return issue(tokens, response)
    }

    @PostMapping("/login")
    suspend fun login(
        @RequestBody body: LoginBody,
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ): SessionView {
        val tokens =
            clients.identityService.authenticate(
                AuthenticateRequest
                    .newBuilder()
                    .setEmail(body.email)
                    .setPassword(body.password)
                    .setUserAgent(request.headers.getFirst("User-Agent").orEmpty())
                    .setIp(addresses.of(request))
                    .build(),
                currentCaller().metadata(),
            )
        return issue(tokens, response)
    }

    /**
     * Exchanges the cookie for a new access token.
     *
     * The refresh token is read from the cookie only. Accepting it from the body as well
     * would hand an attacker a way to use a token they had stolen some other way, and would
     * make the httpOnly flag decorative.
     */
    @PostMapping("/refresh")
    suspend fun refresh(
        @RequestBody(required = false) body: RefreshBody?,
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ): SessionView {
        val cookie =
            request.cookies
                .getFirst(REFRESH_COOKIE)
                ?.value
                ?.takeIf(String::isNotBlank)
                ?: throw GatewayException(HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Nedostaje sesija")

        val tokens =
            clients.identityService.refresh(
                RefreshRequest
                    .newBuilder()
                    .setRefreshToken(cookie)
                    .setUserAgent(request.headers.getFirst("User-Agent").orEmpty())
                    .setIp(addresses.of(request))
                    .setAttemptId(body?.attemptId.orEmpty())
                    .build(),
                currentCaller().metadata(),
            )
        return issue(tokens, response)
    }

    @PostMapping("/logout")
    suspend fun logout(
        request: ServerHttpRequest,
        response: ServerHttpResponse,
    ): Map<String, String> {
        val cookie = request.cookies.getFirst(REFRESH_COOKIE)?.value
        if (!cookie.isNullOrBlank()) {
            clients.identityService.revoke(
                RevokeRequest.newBuilder().setRefreshToken(cookie).build(),
                currentCaller().metadata(),
            )
        }
        currentCaller().token?.let { endedSessions.endSession(it).awaitSingle() }
        response.addCookie(cookie("", Duration.ZERO))
        return mapOf("status" to "signed-out")
    }

    /** Ends every session this account has, on every device. */
    @PostMapping("/logout-everywhere")
    suspend fun logoutEverywhere(response: ServerHttpResponse): ResponseEntity<String> {
        val caller = requireCaller()
        clients.identityService.revoke(RevokeRequest.newBuilder().setAllSessions(true).build(), currentCaller().metadata())
        endedSessions.endSession(caller).awaitSingle()
        endedSessions.endAllOf(caller.subject).awaitSingle()
        response.addCookie(cookie("", Duration.ZERO))
        return ResponseEntity.noContent().build()
    }

    // ---- passwords and addresses ------------------------------------------

    /** Answers the same whether or not the address has an account. */
    @PostMapping("/password/forgotten")
    suspend fun forgotten(
        @RequestBody body: String,
    ): ResponseEntity<String> {
        clients.identityService.requestPasswordReset(
            json.parse(body, RequestPasswordResetRequest.newBuilder()).build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/password/reset")
    suspend fun reset(
        @RequestBody body: String,
    ): ResponseEntity<String> {
        clients.identityService.resetPassword(json.parse(body, ResetPasswordRequest.newBuilder()).build(), currentCaller().metadata())
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/password/change")
    suspend fun changePassword(
        @RequestBody body: String,
    ): ResponseEntity<String> {
        val caller = requireCaller()
        clients.identityService.changePassword(json.parse(body, ChangePasswordRequest.newBuilder()).build(), currentCaller().metadata())
        // The event says so too, only later. By the time this page says that the others are signed out, they are.
        // The page itself renews its token, which only the session that is left can do.
        endedSessions.endAllOf(caller.subject).awaitSingle()
        return ResponseEntity.noContent().build()
    }

    @PutMapping("/me")
    suspend fun updateMe(
        @RequestBody body: String,
    ): JsonNode {
        requireCaller()
        return clients.identityService
            .updateProfile(json.parse(body, UpdateProfileRequest.newBuilder()).build(), currentCaller().metadata())
            .let(::profileOf)
    }

    /** Sends a link to the new address. Nothing changes until it is opened. */
    @PostMapping("/email/change")
    suspend fun changeEmail(
        @RequestBody body: String,
    ): ResponseEntity<String> {
        requireCaller()
        clients.identityService.requestEmailChange(
            json.parse(body, RequestEmailChangeRequest.newBuilder()).build(),
            currentCaller().metadata(),
        )
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/email/send-link")
    suspend fun sendVerification(): ResponseEntity<String> {
        requireCaller()
        clients.identityService.sendVerificationEmail(Empty.getDefaultInstance(), currentCaller().metadata())
        return ResponseEntity.noContent().build()
    }

    @PostMapping("/email/verify")
    suspend fun verifyEmail(
        @RequestBody body: String,
    ): ResponseEntity<String> {
        clients.identityService.verifyEmail(json.parse(body, VerifyEmailRequest.newBuilder()).build(), currentCaller().metadata())
        return ResponseEntity.noContent().build()
    }

    @GetMapping("/me")
    suspend fun me(): JsonNode {
        requireCaller()
        return clients.identityService
            .getMe(Empty.getDefaultInstance(), currentCaller().metadata())
            .let(::profileOf)
    }

    private fun issue(
        tokens: AuthTokens,
        response: ServerHttpResponse,
    ): SessionView {
        response.addCookie(cookie(tokens.refreshToken, REFRESH_TTL))
        return SessionView(
            accessToken = tokens.accessToken,
            expiresInSeconds = tokens.expiresInSeconds,
            profile = profileOf(tokens.profile),
        )
    }

    /**
     * SameSite=Strict and a path of /api/auth: the cookie is only ever sent to the endpoints
     * that need it, and never on a cross-site request.
     */
    private fun cookie(
        value: String,
        maxAge: Duration,
    ): ResponseCookie =
        ResponseCookie
            .from(REFRESH_COOKIE, value)
            .httpOnly(true)
            .secure(true)
            .sameSite("Strict")
            .path("/api/auth")
            .maxAge(maxAge)
            .build()

    private fun profileOf(profile: UserProfile): JsonNode = mapper.readTree(json.render(profile))

    private companion object {
        const val REFRESH_COOKIE = "reservario_refresh"
        val REFRESH_TTL: Duration = Duration.ofDays(30)
    }
}
