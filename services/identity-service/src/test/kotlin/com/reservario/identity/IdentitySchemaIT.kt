package com.reservario.identity

import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.postgresql.util.PSQLException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.simple.JdbcClient
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/** The schema is the design, so the constraints get tested like any other behaviour. */
@Tag("integration")
class IdentitySchemaIT {
    private val jdbc =
        JdbcClient.create(
            Containers.migrated("identity_schema_it", "classpath:db/shared", "classpath:db/migration"),
        )

    private fun newUser(email: String = "gost${UUID.randomUUID()}@example.com"): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql("INSERT INTO user_account (id, email, display_name) VALUES (:id, :email, 'Test')")
            .param("id", id)
            .param("email", email)
            .update()
        return id
    }

    private fun roleId(key: String): UUID =
        jdbc
            .sql("SELECT id FROM role WHERE key = :key")
            .param("key", key)
            .query(UUID::class.java)
            .single()

    private fun assign(
        user: UUID,
        role: UUID,
        scopeType: String,
        scopeId: UUID?,
    ) = jdbc
        .sql(
            """
            INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id)
            VALUES (:id, :user, :role, :scopeType, :scopeId)
            """.trimIndent(),
        ).param("id", Uuid7.generate())
        .param("user", user)
        .param("role", role)
        .param("scopeType", scopeType)
        .param("scopeId", scopeId)
        .update()

    /**
     * Asserts the database refused the write, and that it was refused by the specific
     * constraint named. Without the name, any incidental failure would look like a pass.
     */
    private fun assertViolates(
        constraint: String,
        block: () -> Unit,
    ) {
        val failure = assertFailsWith<DataIntegrityViolationException> { block() }
        val psql =
            generateSequence(failure as Throwable) { it.cause }
                .filterIsInstance<PSQLException>()
                .firstOrNull()
        val actual = psql?.serverErrorMessage?.constraint ?: failure.message.orEmpty()
        assertTrue(
            actual.contains(constraint),
            "expected constraint '$constraint' to reject the write, but got '$actual'",
        )
    }

    @Test
    fun `migrations apply cleanly`() {
        val tables =
            jdbc
                .sql("SELECT count(*) FROM information_schema.tables WHERE table_schema = 'identity_schema_it'")
                .query(Int::class.java)
                .single()

        assertTrue(tables >= 12, "expected the identity tables plus shared infrastructure, found $tables")
    }

    @Test
    fun `a global assignment may not carry a restaurant id`() {
        val user = newUser()

        assertViolates("ck_scope") { assign(user, roleId("ADMIN"), "GLOBAL", UUID.randomUUID()) }
    }

    @Test
    fun `a restaurant assignment must carry a restaurant id`() {
        val user = newUser()

        assertViolates("ck_scope") { assign(user, roleId("MANAGER"), "RESTAURANT", null) }
    }

    @Test
    fun `the same role cannot be granted twice at the same restaurant`() {
        val user = newUser()
        val restaurant = UUID.randomUUID()
        assign(user, roleId("MANAGER"), "RESTAURANT", restaurant)

        assertViolates("ux_assignment") { assign(user, roleId("MANAGER"), "RESTAURANT", restaurant) }
    }

    @Test
    fun `a duplicate global assignment is caught even though the scope is null`() {
        val user = newUser()
        assign(user, roleId("ADMIN"), "GLOBAL", null)

        // Without NULLS NOT DISTINCT this second insert would succeed, because null <> null.
        assertViolates("ux_assignment") { assign(user, roleId("ADMIN"), "GLOBAL", null) }
    }

    @Test
    fun `the same role at two restaurants is allowed`() {
        val user = newUser()

        assign(user, roleId("SERVER"), "RESTAURANT", UUID.randomUUID())
        assign(user, roleId("SERVER"), "RESTAURANT", UUID.randomUUID())

        val count =
            jdbc
                .sql("SELECT count(*) FROM user_role_assignment WHERE user_id = :id")
                .param("id", user)
                .query(Int::class.java)
                .single()
        assertEquals(2, count)
    }

    @Test
    fun `email uniqueness ignores case`() {
        newUser("Marko.Petrovic@example.com")

        assertViolates("user_account_email_key") { newUser("marko.petrovic@EXAMPLE.com") }
    }

    @Test
    fun `the permission version table can only ever hold one row`() {
        assertViolates("permission_version_pkey") {
            jdbc.sql("INSERT INTO permission_version (id, version) VALUES (true, 2)").update()
        }
    }

    @Test
    fun `the seeded catalogue has every role and permission`() {
        val permissions = jdbc.sql("SELECT count(*) FROM permission").query(Int::class.java).single()
        val roles = jdbc.sql("SELECT count(*) FROM role").query(Int::class.java).single()

        assertEquals(34, permissions, "33 permissions plus the ADMIN wildcard")
        assertEquals(7, roles)
    }

    private fun permissionsOf(role: String): Set<String> =
        jdbc
            .sql(
                """
                SELECT p.key FROM role r
                JOIN role_permission rp ON rp.role_id = r.id
                JOIN permission p ON p.id = rp.permission_id
                WHERE r.key = :role
                """.trimIndent(),
            ).param("role", role)
            .query(String::class.java)
            .list()
            .filterNotNull()
            .toSet()

    @Test
    fun `a customer can book but cannot void an order`() {
        val customer = permissionsOf("CUSTOMER")

        assertTrue("reservation:create" in customer)
        assertTrue("order:void" !in customer)
        assertTrue("schedule:write:template" !in customer)
    }

    /**
     * The one grant a customer must never hold.
     *
     * CUSTOMER is assigned at GLOBAL scope — a guest books wherever they like rather than
     * belonging to one restaurant — and a global role applies at every restaurant. So a
     * permission granted to CUSTOMER is granted at every restaurant in the system, and
     * `reservation:read` guards the evening's book: names, phone numbers, who is sitting
     * where. Nothing a guest legitimately does needs it; their own bookings are reached by
     * ownership, which is checked before any permission.
     */
    @Test
    fun `a customer cannot read a restaurant's book`() {
        val customer = permissionsOf("CUSTOMER")

        assertTrue("reservation:read" !in customer, "a global grant here exposes every restaurant's guest list")
        assertTrue("reservation:create" in customer, "but they must still be able to book")
        assertTrue("reservation:cancel" in customer, "and cancel, which the row's owner check authorises")
    }

    @Test
    fun `a server may take payments but not void or discount`() {
        val server = permissionsOf("SERVER")

        assertTrue("payment:take" in server)
        assertTrue("order:void" !in server)
        assertTrue("discount:apply" !in server)
    }

    @Test
    fun `only staff roles may edit today's schedule and only managers the template`() {
        assertTrue("schedule:write:today" in permissionsOf("HOST"))
        assertTrue("schedule:write:template" !in permissionsOf("HOST"))
        assertTrue("schedule:write:template" in permissionsOf("MANAGER"))
    }

    @Test
    fun `the owner holds every permission except the platform wildcard`() {
        val owner = permissionsOf("OWNER")
        val all =
            jdbc
                .sql("SELECT key FROM permission WHERE key <> '*'")
                .query(String::class.java)
                .list()
                .toSet()

        assertEquals(all, owner)
    }

    @Test
    fun `admin holds the wildcard`() {
        assertEquals(setOf("*"), permissionsOf("ADMIN"))
    }
}
