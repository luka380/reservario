package com.reservario.identity

import com.google.protobuf.Empty
import com.reservario.contracts.identity.v1.AssignRoleRequest
import com.reservario.contracts.identity.v1.AuthenticateRequest
import com.reservario.contracts.identity.v1.CatalogRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.contracts.identity.v1.ListUsersRequest
import com.reservario.contracts.identity.v1.RefreshRequest
import com.reservario.contracts.identity.v1.RegisterCustomerRequest
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.testing.Containers
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * Boots the whole service against a real database and drives it over a real gRPC channel.
 *
 * Testing through the wire rather than calling the services directly is deliberate: it
 * covers the interceptors, the error mapping and the proto conversions, which is where the
 * previous project's login was broken — the backend and frontend disagreed about the shape
 * of the response and nothing caught it.
 */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
class IdentityEndToEndIT {
    @Autowired private lateinit var grpcServer: GrpcServerRunner

    @Autowired private lateinit var jdbc: JdbcClient

    private val channel: ManagedChannel by lazy {
        ManagedChannelBuilder.forAddress("localhost", grpcServer.boundPort).usePlaintext().build()
    }

    private fun client() = IdentityServiceGrpcKt.IdentityServiceCoroutineStub(channel)

    private fun bearer(accessToken: String) = Metadata().apply { put(CallContext.AUTH_HEADER, "Bearer $accessToken") }

    private fun uniqueEmail() = "gost-${UUID.randomUUID()}@example.com"

    private fun register(
        email: String = uniqueEmail(),
        password: String = "kajmak2026sir",
        name: String = "Marko Petrović",
    ) = runBlocking {
        client().registerCustomer(
            RegisterCustomerRequest
                .newBuilder()
                .setEmail(email)
                .setPassword(password)
                .setDisplayName(name)
                .build(),
        )
    }

    // ---- registration ------------------------------------------------------

    @Test
    fun `registration returns tokens and a customer profile`() {
        val email = uniqueEmail()

        val tokens = register(email = email)

        assertTrue(tokens.accessToken.isNotBlank())
        assertTrue(tokens.refreshToken.isNotBlank())
        assertEquals(600, tokens.expiresInSeconds)
        assertEquals(email, tokens.profile.email)
        assertEquals("Marko Petrović", tokens.profile.displayName)
        assertEquals(
            listOf("CUSTOMER"),
            tokens.profile.scopesList
                .single()
                .rolesList,
        )
    }

    @Test
    fun `the profile comes back with the tokens so a client never decodes the jwt`() {
        val tokens = register()

        assertTrue(tokens.hasProfile(), "the previous project returned a bare token string here")
        assertTrue(
            tokens.profile.id.value
                .isNotBlank(),
        )
    }

    @Test
    fun `the same email cannot register twice`() {
        val email = uniqueEmail()
        register(email = email)

        val failure = assertFailsWith<StatusException> { register(email = email) }

        assertEquals(Status.Code.ALREADY_EXISTS, failure.status.code)
    }

    @Test
    fun `a weak password is refused`() {
        val failure = assertFailsWith<StatusException> { register(password = "kratko1") }

        assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
    }

    @Test
    fun `a malformed email is refused`() {
        val failure = assertFailsWith<StatusException> { register(email = "not-an-email") }

        assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
    }

    // ---- authentication ----------------------------------------------------

    private fun login(
        email: String,
        password: String,
    ) = runBlocking {
        client().authenticate(
            AuthenticateRequest
                .newBuilder()
                .setEmail(email)
                .setPassword(password)
                .build(),
        )
    }

    @Test
    fun `a registered user can log in`() {
        val email = uniqueEmail()
        register(email = email)

        val tokens = login(email, "kajmak2026sir")

        assertEquals(email, tokens.profile.email)
    }

    @Test
    fun `login is case-insensitive on the email`() {
        val email = uniqueEmail()
        register(email = email)

        val tokens = login(email.uppercase(), "kajmak2026sir")

        assertEquals(email, tokens.profile.email)
    }

    @Test
    fun `a wrong password is refused`() {
        val email = uniqueEmail()
        register(email = email)

        val failure = assertFailsWith<StatusException> { login(email, "pogresna2026") }

        assertEquals(Status.Code.UNAUTHENTICATED, failure.status.code)
    }

    @Test
    fun `an unknown account fails the same way as a wrong password`() {
        val unknown = assertFailsWith<StatusException> { login(uniqueEmail(), "kajmak2026sir") }

        val email = uniqueEmail()
        register(email = email)
        val wrongPassword = assertFailsWith<StatusException> { login(email, "pogresna2026") }

        // Identical responses, so the login form cannot be used to discover who has an account.
        assertEquals(wrongPassword.status.code, unknown.status.code)
        assertEquals(wrongPassword.status.description, unknown.status.description)
    }

    @Test
    fun `five wrong passwords lock the account even for the right one`() {
        val email = uniqueEmail()
        register(email = email)

        repeat(5) {
            assertFailsWith<StatusException> { login(email, "pogresna2026") }
        }

        val locked = assertFailsWith<StatusException> { login(email, "kajmak2026sir") }
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, locked.status.code)
    }

    // ---- refresh rotation --------------------------------------------------

    private fun refresh(token: String) =
        runBlocking {
            client().refresh(refreshRequest(token))
        }

    private fun refreshRequest(token: String) = RefreshRequest.newBuilder().setRefreshToken(token).build()

    @Test
    fun `refreshing returns a new pair and invalidates nothing yet`() {
        val first = register()

        val second = refresh(first.refreshToken)

        assertNotEquals(first.refreshToken, second.refreshToken, "the refresh token must rotate")
        assertTrue(second.accessToken.isNotBlank())
        assertEquals(first.profile.id, second.profile.id)
    }

    @Test
    fun `a chain of refreshes keeps working`() {
        var tokens = register()

        repeat(3) { tokens = refresh(tokens.refreshToken) }

        assertTrue(tokens.accessToken.isNotBlank())
    }

    @Test
    fun `replaying a spent refresh token revokes the whole family`() {
        val first = register()
        val second = refresh(first.refreshToken)

        // The stolen copy is presented after the legitimate client already rotated.
        val replay = assertFailsWith<StatusException> { refresh(first.refreshToken) }
        assertEquals(Status.Code.UNAUTHENTICATED, replay.status.code)

        // And the legitimate client's own token is now dead too — there is no way to tell
        // which of the two holders is the thief.
        val afterRevocation = assertFailsWith<StatusException> { refresh(second.refreshToken) }
        assertEquals(Status.Code.UNAUTHENTICATED, afterRevocation.status.code)
    }

    /**
     * Rotation is only a defence if a token buys exactly one successor. Reading "not used yet"
     * and then marking it used are two steps, and both halves of a race passed the first.
     */
    @Test
    fun `one refresh token presented twice at once is honoured once`() {
        repeat(5) {
            val tokens = register()

            val outcomes =
                runBlocking(Dispatchers.IO) {
                    List(4) { async { runCatching { client().refresh(refreshRequest(tokens.refreshToken)) } } }.awaitAll()
                }

            assertEquals(1, outcomes.count { it.isSuccess })
        }
    }

    // ---- a page reloaded while it refreshes ---------------------------------

    private fun refresh(
        token: String,
        attempt: String,
    ) = runBlocking {
        client().refresh(refreshRequest(token).toBuilder().setAttemptId(attempt).build())
    }

    @Test
    fun `asking again after losing the answer keeps the session`() {
        val tokens = register()
        val attempt = UUID.randomUUID().toString()
        refresh(tokens.refreshToken, attempt)

        // Reloaded twice before anything came back.
        refresh(tokens.refreshToken, attempt)
        val answer = refresh(tokens.refreshToken, attempt)

        assertEquals(tokens.profile.id, refresh(answer.refreshToken).profile.id)
    }

    @Test
    fun `a stolen token is still caught when the thief cannot name the attempt`() {
        val tokens = register()
        val answer = refresh(tokens.refreshToken, UUID.randomUUID().toString())

        assertFailsWith<StatusException> { refresh(tokens.refreshToken, UUID.randomUUID().toString()) }

        assertFailsWith<StatusException>("the family is revoked") { refresh(answer.refreshToken) }
    }

    @Test
    fun `an answer that was used cannot be asked for again`() {
        val tokens = register()
        val attempt = UUID.randomUUID().toString()
        val answer = refresh(tokens.refreshToken, attempt)
        val next = refresh(answer.refreshToken, UUID.randomUUID().toString())

        assertFailsWith<StatusException> { refresh(tokens.refreshToken, attempt) }

        assertFailsWith<StatusException>("the family is revoked") { refresh(next.refreshToken) }
    }

    @Test
    fun `an unknown refresh token is refused`() {
        val failure = assertFailsWith<StatusException> { refresh("not-a-real-token") }

        assertEquals(Status.Code.UNAUTHENTICATED, failure.status.code)
    }

    // ---- keys and catalogue ------------------------------------------------

    @Test
    fun `the service publishes a jwks containing its signing key`() {
        val jwks = runBlocking { client().getJwks(Empty.getDefaultInstance()) }

        assertTrue(jwks.keysCount >= 1)
        val key = jwks.getKeys(0)
        assertEquals("RSA", key.kty)
        assertEquals("RS256", key.alg)
        assertTrue(key.n.isNotBlank() && key.e.isNotBlank())
    }

    @Test
    fun `the permission catalogue lists roles and their permissions`() {
        val catalog = runBlocking { client().getPermissionCatalog(CatalogRequest.getDefaultInstance()) }

        val manager = catalog.rolesList.single { it.key == "MANAGER" }
        assertTrue("order:void" in manager.permissionsList)
        assertTrue("schedule:write:template" in manager.permissionsList)
        val customer = catalog.rolesList.single { it.key == "CUSTOMER" }
        assertTrue("order:void" !in customer.permissionsList)
    }

    @Test
    fun `a caller that is already current is told nothing changed`() {
        val first = runBlocking { client().getPermissionCatalog(CatalogRequest.getDefaultInstance()) }

        val second =
            runBlocking {
                client().getPermissionCatalog(
                    CatalogRequest.newBuilder().setKnownPermVersion(first.permVersion).build(),
                )
            }

        assertTrue(second.unchanged)
        assertEquals(0, second.rolesCount)
    }

    // ---- identity and authorisation ----------------------------------------

    @Test
    fun `getMe requires a token`() {
        val failure = assertFailsWith<StatusException> { runBlocking { client().getMe(Empty.getDefaultInstance()) } }

        assertEquals(Status.Code.UNAUTHENTICATED, failure.status.code)
    }

    @Test
    fun `getMe returns the caller's own profile`() {
        val email = uniqueEmail()
        val tokens = register(email = email)

        val profile = runBlocking { client().getMe(Empty.getDefaultInstance(), bearer(tokens.accessToken)) }

        assertEquals(email, profile.email)
    }

    @Test
    fun `a customer cannot assign roles`() {
        val tokens = register()
        val victim = register()

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    client().assignRole(
                        AssignRoleRequest
                            .newBuilder()
                            .setUserId(victim.profile.id)
                            .setRoleKey("MANAGER")
                            .setScopeType("RESTAURANT")
                            .setScopeId(ProtoUuid.newBuilder().setValue(UUID.randomUUID().toString()).build())
                            .build(),
                        bearer(tokens.accessToken),
                    )
                }
            }

        assertEquals(Status.Code.PERMISSION_DENIED, failure.status.code)
    }

    @Test
    fun `an owner at one restaurant cannot assign roles at another`() {
        val restaurantA = UUID.randomUUID()
        val restaurantB = UUID.randomUUID()
        val owner = register()
        val victim = register()
        grantRole(UUID.fromString(owner.profile.id.value), "OWNER", restaurantA)
        val ownerToken = login(owner.profile.email, "kajmak2026sir").accessToken

        runBlocking {
            client().assignRole(assignRequest(victim.profile.id, "SERVER", restaurantA), bearer(ownerToken))
        }

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    client().assignRole(assignRequest(victim.profile.id, "SERVER", restaurantB), bearer(ownerToken))
                }
            }
        assertEquals(Status.Code.PERMISSION_DENIED, failure.status.code)
    }

    @Test
    fun `a manager cannot hand out roles at all`() {
        val restaurant = UUID.randomUUID()
        val manager = register()
        val victim = register()
        grantRole(UUID.fromString(manager.profile.id.value), "MANAGER", restaurant)
        val managerToken = login(manager.profile.email, "kajmak2026sir").accessToken

        // Managers run the restaurant; handing out roles is an owner's decision.
        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    client().assignRole(assignRequest(victim.profile.id, "SERVER", restaurant), bearer(managerToken))
                }
            }

        assertEquals(Status.Code.PERMISSION_DENIED, failure.status.code)
    }

    @Test
    fun `an assigned role shows up in the next token`() {
        val restaurant = UUID.randomUUID()
        val user = register()
        grantRole(UUID.fromString(user.profile.id.value), "MANAGER", restaurant)

        val tokens = login(user.profile.email, "kajmak2026sir")

        val scope = tokens.profile.scopesList.single { it.restaurantId.value == restaurant.toString() }
        assertEquals(listOf("MANAGER"), scope.rolesList)
    }

    @Test
    fun `a role that may only be global is refused at a restaurant`() {
        val restaurant = UUID.randomUUID()
        val owner = register()
        val victim = register()
        grantRole(UUID.fromString(owner.profile.id.value), "OWNER", restaurant)
        val ownerToken = login(owner.profile.email, "kajmak2026sir").accessToken

        val failure =
            assertFailsWith<StatusException> {
                runBlocking {
                    client().assignRole(assignRequest(victim.profile.id, "ADMIN", restaurant), bearer(ownerToken))
                }
            }

        // The caller is allowed to assign roles here; ADMIN simply is not a restaurant role.
        assertEquals(Status.Code.INVALID_ARGUMENT, failure.status.code)
    }

    @Test
    fun `only someone who manages users may list a restaurant's staff accounts`() {
        val restaurant = UUID.randomUUID()
        val owner = register()
        val customer = register()
        grantRole(UUID.fromString(owner.profile.id.value), "OWNER", restaurant)
        val ownerToken = login(owner.profile.email, "kajmak2026sir").accessToken
        val request =
            ListUsersRequest
                .newBuilder()
                .setRestaurantId(ProtoUuid.newBuilder().setValue(restaurant.toString()).build())
                .build()

        val anonymous = assertFailsWith<StatusException> { runBlocking { client().listUsers(request) } }
        val outsider =
            assertFailsWith<StatusException> {
                runBlocking { client().listUsers(request, bearer(customer.accessToken)) }
            }
        val listed = runBlocking { client().listUsers(request, bearer(ownerToken)) }

        assertEquals(Status.Code.UNAUTHENTICATED, anonymous.status.code)
        assertEquals(Status.Code.PERMISSION_DENIED, outsider.status.code)
        assertEquals(listOf(owner.profile.id), listed.usersList.map { it.id })
    }

    private fun assignRequest(
        userId: ProtoUuid,
        role: String,
        restaurant: UUID,
    ) = AssignRoleRequest
        .newBuilder()
        .setUserId(userId)
        .setRoleKey(role)
        .setScopeType("RESTAURANT")
        .setScopeId(ProtoUuid.newBuilder().setValue(restaurant.toString()).build())
        .build()

    /** Granted out of band, the way a seeder or an existing owner would. */
    private fun grantRole(
        userId: UUID,
        roleKey: String,
        restaurantId: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id)
                VALUES (:id, :user, (SELECT id FROM role WHERE key = :role), 'RESTAURANT', :scope)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("user", userId)
            .param("role", roleKey)
            .param("scope", restaurantId)
            .update()
    }

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { Containers.postgres.jdbcUrl }
            registry.add("spring.datasource.username") { Containers.postgres.username }
            registry.add("spring.datasource.password") { Containers.postgres.password }
            // Port 0 lets the OS choose, so a developer's own stack can stay up while tests run.
            registry.add("reservario.security.key-encryption-secret") { "for-these-tests-and-nothing-else-0123456789" }
            registry.add("reservario.grpc.port") { 0 }
        }

        @JvmStatic
        @AfterAll
        fun stopChannels() = Unit
    }
}
