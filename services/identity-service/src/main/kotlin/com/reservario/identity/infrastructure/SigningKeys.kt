package com.reservario.identity.infrastructure

import com.reservario.identity.domain.SigningKeyRecord
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.security.GeneralSecurityException
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.security.spec.PKCS8EncodedKeySpec
import java.security.spec.X509EncodedKeySpec
import java.sql.ResultSet
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.UUID

@Repository
class SigningKeyRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(record: SigningKeyRecord) {
        jdbc
            .sql(
                """
                INSERT INTO signing_key (kid, algorithm, public_key_pem, private_key_enc, active, retires_at)
                VALUES (:kid, 'RS256', :publicKey, :privateKey, :active, :retiresAt)
                """.trimIndent(),
            ).param("kid", record.kid)
            .param("publicKey", record.publicKeyPem)
            .param("privateKey", record.privateKeyEncrypted)
            .param("active", record.active)
            .param("retiresAt", record.retiresAt?.let(java.sql.Timestamp::from))
            .update()
    }

    fun activeKey(): SigningKeyRecord? =
        jdbc
            .sql("SELECT * FROM signing_key WHERE active = true ORDER BY created_at DESC LIMIT 1")
            .query(::mapKey)
            .optional()
            .orElse(null)

    /** Every key still worth publishing: a retired key must stay verifiable until its tokens expire. */
    fun publishableKeys(now: Instant): List<SigningKeyRecord> =
        jdbc
            .sql("SELECT * FROM signing_key WHERE retires_at IS NULL OR retires_at > :now ORDER BY created_at DESC")
            .param("now", java.sql.Timestamp.from(now))
            .query(::mapKey)
            .list()

    fun deactivateAll(retiresAt: Instant) {
        jdbc
            .sql("UPDATE signing_key SET active = false, retires_at = :retiresAt WHERE active = true")
            .param("retiresAt", java.sql.Timestamp.from(retiresAt))
            .update()
    }

    @Suppress("UNUSED_PARAMETER")
    private fun mapKey(
        rs: ResultSet,
        rowNum: Int,
    ) = SigningKeyRecord(
        kid = rs.getString("kid"),
        publicKeyPem = rs.getString("public_key_pem"),
        privateKeyEncrypted = rs.getBytes("private_key_enc"),
        active = rs.getBoolean("active"),
        retiresAt = rs.getTimestamp("retires_at")?.toInstant(),
        createdAt = rs.getTimestamp("created_at").toInstant(),
    )
}

/** An unsealed key pair, ready to sign or verify. */
data class ActiveSigningKey(
    val kid: String,
    val publicKey: RSAPublicKey,
    val privateKey: RSAPrivateKey,
)

/**
 * Owns the service's signing keys: creates one on first boot, unseals the active one for
 * signing, and publishes every key that is still worth verifying against.
 *
 * Rotation keeps the outgoing key publishable until its last token has expired, so
 * rotating never invalidates a token that was legitimately issued a minute earlier.
 */
class SigningKeys(
    private val repository: SigningKeyRepository,
    private val vault: KeyVault,
    private val clock: Clock = Clock.systemUTC(),
) {
    private val log = LoggerFactory.getLogger(javaClass)

    /**
     * Makes sure there is a key, and that this instance can open it.
     *
     * Called while the service starts, before it accepts a request. Other services copy the
     * published keys when they start, so a key that only appears with the first sign-in is one
     * they have never heard of. It is also the moment to find out that KEY_ENCRYPTION_SECRET is
     * not the one the stored key was sealed with, rather than at the first sign-in.
     */
    fun prepare() {
        try {
            active()
        } catch (e: GeneralSecurityException) {
            throw IllegalStateException(
                "The stored signing key cannot be opened: KEY_ENCRYPTION_SECRET is not the one it was sealed with",
                e,
            )
        }
    }

    fun active(): ActiveSigningKey {
        val record = repository.activeKey() ?: createKey()
        return unseal(record)
    }

    fun publishable(): List<Pair<String, RSAPublicKey>> =
        repository.publishableKeys(Instant.now(clock)).map { it.kid to readPublic(it.publicKeyPem) }

    /** Rotates when the active key has served its time. Returns whether it did. */
    fun rotateIfOlderThan(
        maxAge: Duration,
        overlap: Duration,
    ): Boolean {
        val createdAt = repository.activeKey()?.createdAt ?: return false
        if (createdAt.plus(maxAge).isAfter(Instant.now(clock))) return false
        rotate(overlap)
        return true
    }

    /** Mints a new key and retires the current one after [overlap]. */
    fun rotate(overlap: Duration): ActiveSigningKey {
        repository.deactivateAll(Instant.now(clock).plus(overlap))
        log.info("signing key rotated, previous key remains publishable for {}", overlap)
        return unseal(createKey())
    }

    private fun createKey(): SigningKeyRecord {
        val pair = KeyPairGenerator.getInstance("RSA").apply { initialize(KEY_SIZE) }.generateKeyPair()
        val record =
            SigningKeyRecord(
                kid = UUID.randomUUID().toString(),
                publicKeyPem = Base64.getEncoder().encodeToString(pair.public.encoded),
                privateKeyEncrypted = vault.seal(pair.private.encoded),
                active = true,
            )
        repository.insert(record)
        log.info("minted signing key {}", record.kid)
        return record
    }

    private fun unseal(record: SigningKeyRecord): ActiveSigningKey =
        ActiveSigningKey(
            kid = record.kid,
            publicKey = readPublic(record.publicKeyPem),
            privateKey =
                KeyFactory
                    .getInstance("RSA")
                    .generatePrivate(PKCS8EncodedKeySpec(vault.open(record.privateKeyEncrypted))) as RSAPrivateKey,
        )

    private fun readPublic(encoded: String): RSAPublicKey =
        KeyFactory
            .getInstance("RSA")
            .generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(encoded))) as RSAPublicKey

    private companion object {
        const val KEY_SIZE = 2048
    }
}
