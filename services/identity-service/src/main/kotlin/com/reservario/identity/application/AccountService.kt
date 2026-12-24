package com.reservario.identity.application

import com.reservario.contracts.identity.v1.EmailChanged
import com.reservario.contracts.identity.v1.EmailVerified
import com.reservario.contracts.identity.v1.PasswordChanged
import com.reservario.contracts.identity.v1.ProfileChanged
import com.reservario.identity.domain.AccountDetails
import com.reservario.identity.domain.AccountEmail
import com.reservario.identity.domain.AccountEmails
import com.reservario.identity.domain.PasswordPolicy
import com.reservario.identity.domain.UserAccount
import com.reservario.identity.domain.UserStatus
import com.reservario.identity.infrastructure.AccountTokenKind
import com.reservario.identity.infrastructure.AccountTokenRepository
import com.reservario.identity.infrastructure.IdentityEvents
import com.reservario.identity.infrastructure.OpaqueTokens
import com.reservario.identity.infrastructure.PasswordHasher
import com.reservario.identity.infrastructure.RefreshTokenRepository
import com.reservario.identity.infrastructure.UserRepository
import com.reservario.platform.core.error.DomainError
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.dao.DataAccessException
import org.springframework.dao.DuplicateKeyException
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executor
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/** Somewhere to send a message to a person. Must not make the caller wait. */
fun interface AccountMailer {
    fun send(email: AccountEmail)
}

data class AccountLinkSettings(
    /** Where the web application is, for the links in the messages. */
    val webUrl: String,
    val resetTtl: Duration,
    val verificationTtl: Duration,
)

/**
 * Passwords, somebody's own details, and proof that an address belongs to whoever registered it.
 *
 * A link proves control of a mailbox, so it is treated like a password: random, stored only as
 * a hash, good for one use, and gone after a while. The token travels after the `#` of the
 * link, which browsers keep to themselves, so it does not end up in anybody's access log.
 */
@Service
class AccountService(
    private val users: UserRepository,
    private val tokens: AccountTokenRepository,
    private val refreshTokens: RefreshTokenRepository,
    private val hasher: PasswordHasher,
    private val mailer: AccountMailer,
    private val events: IdentityEvents,
    private val transactions: TransactionTemplate,
    @Qualifier("accountMailExecutor") private val background: Executor,
    private val settings: AccountLinkSettings,
    private val clock: Clock,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Sends a link if the address has an account, and says nothing either way.
     *
     * Even looking the address up happens in the background, because an answer that comes back
     * later for real accounts is an answer.
     */
    fun requestPasswordReset(email: String) {
        background.execute {
            try {
                val user = users.findByEmail(email.trim().lowercase())
                if (user != null && user.status != UserStatus.DISABLED) sendResetLink(user)
            } catch (e: DataAccessException) {
                log.error("could not prepare a password reset", e)
            }
        }
    }

    private fun sendResetLink(user: UserAccount) {
        val raw = issue(AccountTokenKind.PASSWORD_RESET, user, settings.resetTtl) ?: return
        mailer.send(
            AccountEmails.passwordReset(user, link("nova-lozinka", raw), settings.resetTtl.toMinutes()),
        )
    }

    /** Signed in already, so there is nothing to hide and a refusal can say why. */
    fun sendVerification(userId: UUID) {
        val user = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())
        if (user.emailVerified) throw DomainError.Conflict("Email adresa je već potvrđena")
        val raw =
            issue(AccountTokenKind.EMAIL_VERIFICATION, user, settings.verificationTtl)
                ?: throw DomainError.RateLimited(REQUEST_WINDOW.seconds.toInt())
        mailer.send(
            AccountEmails.verification(user, link("potvrda-emaila", raw), settings.verificationTtl.toHours()),
        )
    }

    /**
     * A new link, or null when this account has asked too often.
     *
     * The limit is per account, on top of the gateway's limit per address: otherwise anybody
     * could fill somebody else's inbox from many places.
     */
    private fun issue(
        kind: AccountTokenKind,
        user: UserAccount,
        ttl: Duration,
    ): String? =
        transactions.execute<String?> {
            val now = Instant.now(clock)
            users.lock(user.id)
            if (tokens.countSince(kind, user.id, now.minus(REQUEST_WINDOW)) >= MAX_REQUESTS) return@execute null
            // The newest link is the one that works, so an old message lying around does not.
            tokens.spendAllOf(kind, user.id, now)
            OpaqueTokens.generate().also { tokens.insert(kind, user.id, it, now, now.plus(ttl)) }
        }

    fun resetPassword(
        rawToken: String,
        newPassword: String,
    ) {
        // Before the token is spent, so that a password that is too short does not cost the link.
        PasswordPolicy.validate(newPassword)
        val hash = hasher.hash(newPassword)
        val user =
            transactions.execute {
                val now = Instant.now(clock)
                val userId = tokens.spend(AccountTokenKind.PASSWORD_RESET, rawToken, now) ?: throw deadLink()
                val user = users.findById(userId)?.takeIf { it.status != UserStatus.DISABLED } ?: throw deadLink()
                users.setPassword(userId, hash)
                // They opened a message sent there, which is all that verifying asks.
                users.markEmailVerified(userId)
                // Whoever had the old password may still be signed in with it.
                refreshTokens.revokeAllForUser(userId, "password reset", now)
                publishPasswordChanged(user, byReset = true)
                user
            }
        mailer.send(AccountEmails.passwordChanged(user))
    }

    /** Signs every other device out and leaves this one alone. */
    fun changePassword(
        userId: UUID,
        sessionId: UUID,
        currentPassword: String,
        newPassword: String,
    ) {
        PasswordPolicy.validate(newPassword)
        val stored = users.passwordHashOf(userId)
        if (stored == null || !hasher.matches(currentPassword, stored)) {
            throw wrongPassword()
        }
        val hash = hasher.hash(newPassword)
        val user =
            transactions.execute {
                val user = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())
                users.setPassword(userId, hash)
                refreshTokens.revokeAllForUser(userId, "password changed", Instant.now(clock), exceptFamily = sessionId)
                publishPasswordChanged(user, byReset = false)
                user
            }
        mailer.send(AccountEmails.passwordChanged(user))
    }

    fun updateProfile(
        userId: UUID,
        displayName: String,
        phone: String?,
    ) {
        AccountDetails.validate(displayName, phone)
        transactions.execute {
            users.lock(userId)
            val user = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())
            val name = displayName.trim()
            val number = phone?.trim()?.ifEmpty { null }
            if (name == user.displayName && number == user.phone) return@execute
            users.setDetails(userId, name, number)
            events.publish(
                eventType = "profile.changed",
                restaurantId = null,
                streamId = userId,
                payload =
                    ProfileChanged
                        .newBuilder()
                        .setUserId(protoUuid(userId))
                        .setDisplayName(name)
                        .build(),
                actorName = name,
            )
        }
    }

    /**
     * Sends a link to [newEmail]. Until it is opened the account stays where it is, so a mistyped
     * address locks nobody out.
     *
     * It takes the password, because whoever has the mailbox can choose a new one.
     */
    fun requestEmailChange(
        userId: UUID,
        newEmail: String,
        currentPassword: String,
    ) {
        val wanted = AccountDetails.normalise(newEmail)
        AccountDetails.requireValidEmail(wanted)
        val stored = users.passwordHashOf(userId)
        if (stored == null || !hasher.matches(currentPassword, stored)) throw wrongPassword()
        val user = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())
        if (user.email == wanted) throw DomainError.Invalid("newEmail", "To je već adresa ovog naloga")
        if (users.existsByEmail(wanted)) throw takenAddress()
        val raw =
            transactions.execute<String?> {
                issue(AccountTokenKind.EMAIL_VERIFICATION, user, settings.verificationTtl)?.also { tokens.movesTo(it, wanted) }
            } ?: throw DomainError.RateLimited(REQUEST_WINDOW.seconds.toInt())
        mailer.send(AccountEmails.changeOfAddress(user, wanted, link("potvrda-emaila", raw), settings.verificationTtl.toHours()))
    }

    /** Confirms the address the account has, or moves the account to the one the link was sent to. */
    fun verifyEmail(rawToken: String) {
        val left =
            transactions.execute<UserAccount?> {
                val now = Instant.now(clock)
                val (userId, newEmail) = tokens.spendVerification(rawToken, now) ?: throw deadLink()
                val user = users.findById(userId) ?: throw deadLink()
                if (newEmail == null) confirm(user) else move(user, newEmail, now)
                user.takeIf { newEmail != null }
            }
        left?.let { mailer.send(AccountEmails.addressChanged(it)) }
    }

    private fun confirm(user: UserAccount) {
        users.markEmailVerified(user.id)
        events.publish(
            eventType = "email.verified",
            restaurantId = null,
            streamId = user.id,
            payload = EmailVerified.newBuilder().setUserId(protoUuid(user.id)).build(),
            actorName = user.displayName,
        )
    }

    private fun move(
        user: UserAccount,
        newEmail: String,
        now: Instant,
    ) {
        try {
            users.moveTo(user.id, newEmail)
        } catch (_: DuplicateKeyException) {
            // Somebody registered with it while the link was on its way.
            throw takenAddress()
        }
        // A link waiting at the old address would still open the account.
        tokens.spendAllOf(AccountTokenKind.PASSWORD_RESET, user.id, now)
        events.publish(
            eventType = "email.changed",
            restaurantId = null,
            streamId = user.id,
            payload = EmailChanged.newBuilder().setUserId(protoUuid(user.id)).build(),
            actorName = user.displayName,
        )
    }

    private fun wrongPassword() = DomainError.Invalid("currentPassword", "Trenutna lozinka nije tačna")

    private fun takenAddress() = DomainError.Conflict("Nalog sa tom email adresom već postoji")

    private fun publishPasswordChanged(
        user: UserAccount,
        byReset: Boolean,
    ) = events.publish(
        eventType = "password.changed",
        restaurantId = null,
        streamId = user.id,
        payload =
            PasswordChanged
                .newBuilder()
                .setUserId(protoUuid(user.id))
                .setByReset(byReset)
                .build(),
        actorName = user.displayName,
    )

    private fun link(
        page: String,
        rawToken: String,
    ) = "${settings.webUrl.trimEnd('/')}/$page#$rawToken"

    /** Used, expired and invented links are one and the same to whoever is holding one. */
    private fun deadLink() = DomainError.Invalid("token", "Link je iskorišćen ili je istekao. Zatražite novi.")

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private companion object {
        const val MAX_REQUESTS = 3
        val REQUEST_WINDOW: Duration = Duration.ofHours(1)
    }
}
