package com.reservario.identity.infrastructure

import com.reservario.identity.domain.RoleAssignment
import com.reservario.identity.domain.ScopeType
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

@Repository
class RoleRepository(
    private val jdbc: JdbcClient,
) {
    fun roleIdOf(roleKey: String): UUID =
        jdbc
            .sql("SELECT id FROM role WHERE key = :key")
            .param("key", roleKey)
            .query(UUID::class.java)
            .optional()
            .orElseThrow { DomainError.NotFound("role", roleKey) }

    fun assignableScopeOf(roleKey: String): String =
        jdbc
            .sql("SELECT assignable_scope FROM role WHERE key = :key")
            .param("key", roleKey)
            .query(String::class.java)
            .optional()
            .orElseThrow { DomainError.NotFound("role", roleKey) }

    fun assignmentsOf(userId: UUID): List<RoleAssignment> =
        jdbc
            .sql(
                """
                SELECT r.key AS role_key, a.scope_type, a.scope_id, a.expires_at
                FROM user_role_assignment a
                JOIN role r ON r.id = a.role_id
                WHERE a.user_id = :id
                ORDER BY r.key
                """.trimIndent(),
            ).param("id", userId)
            .query(::mapAssignment)
            .list()

    fun assign(
        userId: UUID,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
        grantedBy: UUID?,
        expiresAt: Instant?,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id, granted_by, expires_at)
                VALUES (:id, :user, :role, :scopeType, :scopeId, :grantedBy, :expiresAt)
                ON CONFLICT DO NOTHING
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("user", userId)
            .param("role", roleIdOf(roleKey))
            .param("scopeType", scopeType.name)
            .param("scopeId", scopeId)
            .param("grantedBy", grantedBy)
            .param("expiresAt", expiresAt?.let(java.sql.Timestamp::from))
            .update()
    }

    fun revoke(
        userId: UUID,
        roleKey: String,
        scopeType: ScopeType,
        scopeId: UUID?,
    ): Int =
        jdbc
            .sql(
                """
                DELETE FROM user_role_assignment
                WHERE user_id = :user AND role_id = :role AND scope_type = :scopeType
                  AND scope_id IS NOT DISTINCT FROM :scopeId
                """.trimIndent(),
            ).param("user", userId)
            .param("role", roleIdOf(roleKey))
            .param("scopeType", scopeType.name)
            .param("scopeId", scopeId)
            .update()

    /** Who holds [roleKey] at a restaurant, locked so that two of them cannot both be removed at once. */
    fun lockHolders(
        roleKey: String,
        restaurantId: UUID,
    ): List<UUID> =
        jdbc
            .sql("SELECT user_id FROM user_role_assignment WHERE role_id = :role AND scope_id = :scope FOR UPDATE")
            .param("role", roleIdOf(roleKey))
            .param("scope", restaurantId)
            .query(UUID::class.java)
            .list()
            .filterNotNull()

    /** role key to its permission keys, for the catalogue every other service caches. */
    fun permissionCatalog(): Map<String, Set<String>> =
        jdbc
            .sql(
                """
                SELECT r.key AS role_key, p.key AS permission_key
                FROM role r
                JOIN role_permission rp ON rp.role_id = r.id
                JOIN permission p ON p.id = rp.permission_id
                ORDER BY r.key, p.key
                """.trimIndent(),
            ).query { rs, _ -> rs.getString("role_key") to rs.getString("permission_key") }
            .list()
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, keys) -> keys.toSet() }

    fun permissionVersion(): Int = jdbc.sql("SELECT version FROM permission_version WHERE id = true").query(Int::class.java).single()

    /** Everybody with a role at a restaurant, and every role they hold anywhere, in one query. */
    fun assignmentsOfUsersAt(restaurantId: UUID): Map<UUID, List<RoleAssignment>> =
        jdbc
            .sql(
                """
                SELECT a.user_id, r.key AS role_key, a.scope_type, a.scope_id, a.expires_at
                FROM user_role_assignment a
                JOIN role r ON r.id = a.role_id
                WHERE a.user_id IN (SELECT user_id FROM user_role_assignment WHERE scope_id = :id)
                ORDER BY r.key
                """.trimIndent(),
            ).param("id", restaurantId)
            .query { rs, row -> rs.getObject("user_id", UUID::class.java) to mapAssignment(rs, row) }
            .list()
            .groupBy({ it.first }, { it.second })

    @Suppress("UNUSED_PARAMETER")
    private fun mapAssignment(
        rs: ResultSet,
        rowNum: Int,
    ) = RoleAssignment(
        roleKey = rs.getString("role_key"),
        scopeType = ScopeType.valueOf(rs.getString("scope_type")),
        scopeId = rs.getObject("scope_id", UUID::class.java),
        expiresAt = rs.getTimestamp("expires_at")?.toInstant(),
    )
}
