package com.reservario.identity.application

import com.reservario.identity.domain.RoleAssignment
import com.reservario.identity.domain.UserAccount
import com.reservario.identity.domain.UserStatus
import com.reservario.identity.infrastructure.RoleRepository
import com.reservario.identity.infrastructure.SigningKeys
import com.reservario.identity.infrastructure.UserRepository
import com.reservario.platform.core.error.DomainError
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import java.util.UUID

data class Profile(
    val user: UserAccount,
    val assignments: List<RoleAssignment>,
    val permVersion: Int,
)

data class JwkView(
    val kid: String,
    val modulus: String,
    val exponent: String,
)

data class CatalogView(
    val permVersion: Int,
    val roles: Map<String, Set<String>>,
    val unchanged: Boolean,
)

@Service
@Transactional(readOnly = true)
class IdentityQueryService(
    private val users: UserRepository,
    private val roles: RoleRepository,
    private val signingKeys: SigningKeys,
) {
    fun profileOf(userId: UUID): Profile {
        val user = users.findById(userId) ?: throw DomainError.NotFound("user", userId.toString())
        return Profile(user, roles.assignmentsOf(user.id), roles.permissionVersion())
    }

    fun usersAt(restaurantId: UUID): List<Profile> {
        val permVersion = roles.permissionVersion()
        val assignments = roles.assignmentsOfUsersAt(restaurantId)
        return users.findAll(assignments.keys).map { Profile(it, assignments.getValue(it.id), permVersion) }
    }

    /**
     * Somebody a manager wants to add to their staff, by the exact address that person gave them.
     *
     * An address nobody has confirmed is answered like one that is not here: anybody could have
     * registered with it, and would be handed the job in place of its owner.
     */
    fun findConfirmed(email: String): UserAccount =
        users
            .findByEmail(email.trim().lowercase())
            ?.takeIf { it.emailVerified && it.status != UserStatus.DISABLED }
            ?: throw DomainError.NotFound("account", "")

    /**
     * A caller that is already current gets `unchanged` and no payload, so services can poll
     * cheaply instead of re-downloading the catalogue on every cache miss.
     */
    fun catalog(knownVersion: Int): CatalogView {
        val current = roles.permissionVersion()
        if (knownVersion == current) return CatalogView(current, emptyMap(), unchanged = true)
        return CatalogView(current, roles.permissionCatalog(), unchanged = false)
    }

    fun jwks(): List<JwkView> =
        signingKeys.publishable().map { (kid, key) ->
            JwkView(kid = kid, modulus = base64Url(key), exponent = exponentOf(key))
        }

    private fun base64Url(key: RSAPublicKey): String = encode(key.modulus.toByteArray())

    private fun exponentOf(key: RSAPublicKey): String = encode(key.publicExponent.toByteArray())

    /** BigInteger.toByteArray can prefix a sign byte; JWK values are unsigned. */
    private fun encode(raw: ByteArray): String {
        val trimmed = if (raw.size > 1 && raw[0] == 0.toByte()) raw.copyOfRange(1, raw.size) else raw
        return Base64.getUrlEncoder().withoutPadding().encodeToString(trimmed)
    }
}
