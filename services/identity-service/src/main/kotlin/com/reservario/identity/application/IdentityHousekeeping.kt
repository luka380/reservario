package com.reservario.identity.application

import com.reservario.identity.infrastructure.AccountTokenRepository
import com.reservario.identity.infrastructure.RefreshTokenRepository
import com.reservario.identity.infrastructure.SigningKeys
import com.reservario.identity.infrastructure.UserRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock
import java.time.Duration
import java.time.Instant

/** What has to happen from time to time rather than on a request. */
@Component
class IdentityHousekeeping(
    private val refreshTokens: RefreshTokenRepository,
    private val accountTokens: AccountTokenRepository,
    private val users: UserRepository,
    private val signingKeys: SigningKeys,
    private val clock: Clock,
    @Value("\${reservario.security.signing-key-max-age}") private val keyMaxAge: Duration,
    @Value("\${reservario.security.access-token-ttl-seconds}") private val accessTokenTtlSeconds: Long,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /** Tokens that can no longer be used, and sign-in attempts too old to matter. */
    @Scheduled(fixedDelayString = "\${reservario.housekeeping.interval-ms:3600000}")
    fun purge() {
        guarded("purge old tokens") {
            val now = Instant.now(clock)
            val removed = refreshTokens.deleteExpired(now) + accountTokens.deleteExpired(now.minus(KEEP_LINKS))
            users.deleteAttempts(now.minus(KEEP_ATTEMPTS))
            if (removed > 0) log.info("removed {} expired tokens", removed)
        }
    }

    /**
     * Replaces the signing key once it is old enough.
     *
     * The old key stays published for longer than any token signed with it can live, plus the
     * hour the other services keep a copy of the keys.
     */
    @Scheduled(
        initialDelayString = "\${reservario.housekeeping.interval-ms:3600000}",
        fixedDelayString = "\${reservario.housekeeping.interval-ms:3600000}",
    )
    fun rotateSigningKey() {
        guarded("rotate the signing key") {
            signingKeys.rotateIfOlderThan(keyMaxAge, Duration.ofSeconds(accessTokenTtlSeconds).plus(KEY_OVERLAP))
        }
    }

    private fun guarded(
        what: String,
        work: () -> Unit,
    ) {
        try {
            work()
        } catch (e: DataAccessException) {
            log.error("could not {}; trying again later", what, e)
        }
    }

    private companion object {
        val KEEP_LINKS: Duration = Duration.ofDays(7)
        val KEEP_ATTEMPTS: Duration = Duration.ofDays(90)
        val KEY_OVERLAP: Duration = Duration.ofHours(2)
    }
}
