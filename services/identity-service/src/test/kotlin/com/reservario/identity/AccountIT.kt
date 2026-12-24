package com.reservario.identity

import com.google.protobuf.Empty
import com.google.protobuf.Message
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.contracts.identity.v1.AuthTokens
import com.reservario.contracts.identity.v1.AuthenticateRequest
import com.reservario.contracts.identity.v1.ChangePasswordRequest
import com.reservario.contracts.identity.v1.FindUserRequest
import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.contracts.identity.v1.RefreshRequest
import com.reservario.contracts.identity.v1.RegisterCustomerRequest
import com.reservario.contracts.identity.v1.RequestEmailChangeRequest
import com.reservario.contracts.identity.v1.RequestPasswordResetRequest
import com.reservario.contracts.identity.v1.ResetPasswordRequest
import com.reservario.contracts.identity.v1.RevokeRoleRequest
import com.reservario.contracts.identity.v1.UpdateProfileRequest
import com.reservario.contracts.identity.v1.VerifyEmailRequest
import com.reservario.contracts.restaurant.v1.RestaurantCreated
import com.reservario.contracts.restaurant.v1.StaffDeactivated
import com.reservario.identity.application.AccountMailer
import com.reservario.identity.application.IdentityHousekeeping
import com.reservario.identity.domain.AccountEmail
import com.reservario.identity.infrastructure.RestaurantEventConsumer
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.testing.Containers
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.Status
import io.grpc.StatusException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Tag
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import java.time.Duration
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import com.google.protobuf.Any as ProtoAny
import com.reservario.contracts.common.v1.Uuid as ProtoUuid

/**
 * Passwords and confirmed addresses, over the wire, with the mailbox in reach.
 *
 * A database of its own, because some of these look at everybody's tokens.
 */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(AccountIT.Mailbox::class)
class AccountIT {
    @Autowired private lateinit var grpcServer: GrpcServerRunner

    @Autowired private lateinit var jdbc: JdbcClient

    @Autowired private lateinit var mailbox: Mailbox

    @Autowired private lateinit var consumer: RestaurantEventConsumer

    @Autowired private lateinit var housekeeping: IdentityHousekeeping

    private val channel: ManagedChannel by lazy {
        ManagedChannelBuilder.forAddress("localhost", grpcServer.boundPort).usePlaintext().build()
    }

    private fun <T> call(block: suspend IdentityServiceGrpcKt.IdentityServiceCoroutineStub.() -> T): T =
        runBlocking { IdentityServiceGrpcKt.IdentityServiceCoroutineStub(channel).block() }

    private fun refused(block: suspend IdentityServiceGrpcKt.IdentityServiceCoroutineStub.() -> Unit): Status =
        assertFailsWith<StatusException> { call(block) }.status

    private fun bearer(tokens: AuthTokens) = Metadata().apply { put(CallContext.AUTH_HEADER, "Bearer ${tokens.accessToken}") }

    private fun email() = "gost-${UUID.randomUUID()}@example.com"

    private fun registration(
        email: String,
        name: String = "Marko Petrović",
        phone: String = "",
    ): RegisterCustomerRequest =
        RegisterCustomerRequest
            .newBuilder()
            .setEmail(email)
            .setPassword(PASSWORD)
            .setDisplayName(name)
            .setPhone(phone)
            .build()

    private fun register(
        email: String = email(),
        name: String = "Marko Petrović",
    ): AuthTokens = call { registerCustomer(registration(email, name)) }

    private fun login(
        email: String,
        password: String,
    ): AuthTokens = call { authenticate(loginRequest(email, password)) }

    private fun loginRequest(
        email: String,
        password: String,
        ip: String = "203.0.113.7",
    ) = AuthenticateRequest
        .newBuilder()
        .setEmail(email)
        .setPassword(password)
        .setIp(ip)
        .build()

    private fun askForReset(email: String) = call { requestPasswordReset(RequestPasswordResetRequest.newBuilder().setEmail(email).build()) }

    private fun reset(
        token: String,
        password: String,
    ) = ResetPasswordRequest
        .newBuilder()
        .setToken(token)
        .setNewPassword(password)
        .build()

    // ---- forgotten password -------------------------------------------------

    @Test
    fun `a link from the mailbox sets a new password and signs everybody out`() {
        val email = email()
        val before = register(email)
        askForReset(email)
        val message = mailbox.waitFor(email, "Nova lozinka")

        call { resetPassword(reset(message.token(), NEW_PASSWORD)) }

        assertTrue(login(email, NEW_PASSWORD).profile.emailVerified, "opening the message proves the address")
        assertEquals(Status.Code.UNAUTHENTICATED, refused { authenticate(loginRequest(email, PASSWORD)) }.code)
        val old = RefreshRequest.newBuilder().setRefreshToken(before.refreshToken).build()
        assertEquals(Status.Code.UNAUTHENTICATED, refused { refresh(old) }.code)
        mailbox.waitFor(email, "Lozinka je promenjena")
    }

    @Test
    fun `a link works once`() {
        val email = email()
        register(email)
        askForReset(email)
        val token = mailbox.waitFor(email, "Nova lozinka").token()
        call { resetPassword(reset(token, NEW_PASSWORD)) }

        assertEquals(Status.Code.INVALID_ARGUMENT, refused { resetPassword(reset(token, "jos-jedna-2026")) }.code)
        login(email, NEW_PASSWORD)
    }

    @Test
    fun `a password that is too weak does not cost the link`() {
        val email = email()
        register(email)
        askForReset(email)
        val token = mailbox.waitFor(email, "Nova lozinka").token()

        assertEquals(Status.Code.INVALID_ARGUMENT, refused { resetPassword(reset(token, "kratka1")) }.code)

        call { resetPassword(reset(token, NEW_PASSWORD)) }
    }

    @Test
    fun `an old link stops working when a new one is sent, and any link when its time is up`() {
        val email = email()
        register(email)
        askForReset(email)
        val first = mailbox.waitFor(email, "Nova lozinka").token()
        mailbox.clear(email)
        askForReset(email)
        val second = mailbox.waitFor(email, "Nova lozinka").token()

        assertEquals(Status.Code.INVALID_ARGUMENT, refused { resetPassword(reset(first, NEW_PASSWORD)) }.code)
        jdbc.sql("UPDATE password_reset_token SET expires_at = now() - interval '1 second'").update()
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { resetPassword(reset(second, NEW_PASSWORD)) }.code)
    }

    @Test
    fun `asking for an address nobody has looks exactly the same`() {
        askForReset(email())
        askForReset("not even an address")

        val known = email()
        register(known)
        askForReset(known)
        mailbox.waitFor(known, "Nova lozinka")
    }

    @Test
    fun `nobody's inbox can be filled from here`() {
        val email = email()
        register(email)

        repeat(6) { askForReset(email) }

        mailbox.settle()
        assertEquals(3, mailbox.of(email).count { "Nova lozinka" in it.subject })
    }

    @Test
    fun `only a hash of the link is kept`() {
        val email = email()
        register(email)
        askForReset(email)
        val token = mailbox.waitFor(email, "Nova lozinka").token()

        val stored =
            jdbc
                .sql("SELECT token_hash FROM password_reset_token")
                .query(ByteArray::class.java)
                .list()
                .filterNotNull()

        assertTrue(stored.isNotEmpty())
        assertTrue(stored.none { String(it) == token })
        val published =
            jdbc
                .sql("SELECT payload FROM outbox_event")
                .query(ByteArray::class.java)
                .list()
                .filterNotNull()
        assertTrue(published.none { token in String(it, Charsets.ISO_8859_1) }, "an event would keep it for ever")
    }

    // ---- changing it while signed in ---------------------------------------

    @Test
    fun `changing the password signs out the other devices and not this one`() {
        val email = email()
        val here = register(email)
        val elsewhere = login(email, PASSWORD)
        val change =
            ChangePasswordRequest
                .newBuilder()
                .setCurrentPassword(PASSWORD)
                .setNewPassword(NEW_PASSWORD)
                .build()

        call { changePassword(change, bearer(here)) }

        call { refresh(RefreshRequest.newBuilder().setRefreshToken(here.refreshToken).build()) }
        val other = RefreshRequest.newBuilder().setRefreshToken(elsewhere.refreshToken).build()
        assertEquals(Status.Code.UNAUTHENTICATED, refused { refresh(other) }.code)
        login(email, NEW_PASSWORD)
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { changePassword(change, bearer(here)) }.code, "the current one is wrong now")
        assertEquals(Status.Code.UNAUTHENTICATED, refused { changePassword(change) }.code)
    }

    // ---- confirming an address ----------------------------------------------

    @Test
    fun `registering sends a link that confirms the address once`() {
        val email = email()
        val tokens = register(email, name = "<b>Marko</b>")
        assertFalse(tokens.profile.emailVerified)
        val message = mailbox.waitFor(email, "Potvrdite")
        assertFalse("<b>" in message.html, "a name is text, whatever is in it")
        val request = VerifyEmailRequest.newBuilder().setToken(message.token()).build()

        call { verifyEmail(request) }

        assertTrue(call { getMe(Empty.getDefaultInstance(), bearer(tokens)) }.emailVerified)
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { verifyEmail(request) }.code)
        assertEquals(
            Status.Code.ALREADY_EXISTS,
            refused { sendVerificationEmail(Empty.getDefaultInstance(), bearer(tokens)) }.code,
        )
    }

    @Test
    fun `a link for one thing does not do the other`() {
        val email = email()
        register(email)
        val verification = mailbox.waitFor(email, "Potvrdite").token()

        assertEquals(Status.Code.INVALID_ARGUMENT, refused { resetPassword(reset(verification, NEW_PASSWORD)) }.code)
    }

    // ---- somebody's own details ---------------------------------------------

    private fun changeEmail(
        to: String,
        password: String = PASSWORD,
    ) = RequestEmailChangeRequest
        .newBuilder()
        .setNewEmail(to)
        .setCurrentPassword(password)
        .build()

    private fun open(message: AccountEmail) = VerifyEmailRequest.newBuilder().setToken(message.token()).build()

    @Test
    fun `somebody can correct their own name and phone number`() {
        val tokens = register()
        val request =
            UpdateProfileRequest
                .newBuilder()
                .setDisplayName(" Marko Marković ")
                .setPhone("064 123 4567")
                .build()

        val profile = call { updateProfile(request, bearer(tokens)) }
        call { updateProfile(request, bearer(tokens)) }

        assertEquals("Marko Marković" to "064 123 4567", profile.displayName to profile.phone)
        assertEquals(1, published("profile.changed", tokens), "saving the same again is no change")
        assertEquals("", call { updateProfile(request.toBuilder().setPhone("").build(), bearer(tokens)) }.phone)
        val nameless = request.toBuilder().setDisplayName(" ").build()
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { updateProfile(nameless, bearer(tokens)) }.code)
        assertEquals(Status.Code.UNAUTHENTICATED, refused { updateProfile(request) }.code)
    }

    @Test
    fun `an account moves to a new address only when the link sent there is opened`() {
        val (old, new) = email() to email()
        val tokens = register(old)

        call { requestEmailChange(changeEmail(new.uppercase()), bearer(tokens)) }
        val message = mailbox.waitFor(new, "novu")
        login(old, PASSWORD)
        assertEquals(old, call { getMe(Empty.getDefaultInstance(), bearer(tokens)) }.email)

        askForReset(old)
        val waiting = mailbox.waitFor(old, "Nova lozinka").token()
        call { verifyEmail(open(message)) }

        val profile = call { getMe(Empty.getDefaultInstance(), bearer(tokens)) }
        assertEquals(new to true, profile.email to profile.emailVerified)
        login(new, PASSWORD)
        assertEquals(Status.Code.UNAUTHENTICATED, refused { authenticate(loginRequest(old, PASSWORD)) }.code)
        mailbox.waitFor(old, "je promenjena")
        assertEquals(1, published("email.changed", tokens))
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { resetPassword(reset(waiting, NEW_PASSWORD)) }.code, "the old mailbox")
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { verifyEmail(open(message)) }.code)
    }

    @Test
    fun `an address is given only to whoever knows the password, and only while it is free`() {
        val taken = email().also { register(it) }
        val wanted = email()
        val tokens = register()

        assertEquals(Status.Code.INVALID_ARGUMENT, refused { requestEmailChange(changeEmail(wanted, "pogrešna"), bearer(tokens)) }.code)
        assertEquals(Status.Code.ALREADY_EXISTS, refused { requestEmailChange(changeEmail(taken), bearer(tokens)) }.code)
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { requestEmailChange(changeEmail("nije adresa"), bearer(tokens)) }.code)

        call { requestEmailChange(changeEmail(wanted), bearer(tokens)) }
        val message = mailbox.waitFor(wanted, "novu")
        register(wanted)
        assertEquals(Status.Code.ALREADY_EXISTS, refused { verifyEmail(open(message)) }.code)
    }

    @Test
    fun `nothing in an account may be endless`() {
        val endless = "1".repeat(5_000)

        assertEquals(Status.Code.INVALID_ARGUMENT, refused { registerCustomer(registration("$endless@example.com")) }.code)
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { registerCustomer(registration(email(), name = endless)) }.code)
        assertEquals(Status.Code.INVALID_ARGUMENT, refused { registerCustomer(registration(email(), phone = endless)) }.code)
    }

    // ---- finding a colleague ------------------------------------------------

    @Test
    fun `a manager finds somebody by their exact address and learns only their name`() {
        val restaurant = UUID.randomUUID()
        val manager = staff("MANAGER", restaurant)
        val email = email()
        register(email, name = "Jelena Ilić")
        val request = findUser(restaurant, " ${email.uppercase()} ")

        val before = refused { findUser(request, bearer(manager)) }
        confirm(email)
        val found = call { findUser(request, bearer(manager)) }

        assertEquals("Jelena Ilić", found.displayName)
        val nobody = refused { findUser(findUser(restaurant, email()), bearer(manager)) }
        assertEquals(Status.Code.NOT_FOUND, nobody.code)
        assertEquals(nobody.description, before.description, "an unconfirmed address is answered like none at all")
    }

    @Test
    fun `only somebody who manages staff there may look people up`() {
        val restaurant = UUID.randomUUID()
        val email = email()
        register(email)
        confirm(email)
        val request = findUser(restaurant, email)

        assertEquals(Status.Code.UNAUTHENTICATED, refused { findUser(request) }.code)
        assertEquals(Status.Code.PERMISSION_DENIED, refused { findUser(request, bearer(staff("HOST", restaurant))) }.code)
        val elsewhere = staff("MANAGER", UUID.randomUUID())
        assertEquals(Status.Code.PERMISSION_DENIED, refused { findUser(request, bearer(elsewhere)) }.code)
    }

    private fun findUser(
        restaurant: UUID,
        email: String,
    ) = FindUserRequest
        .newBuilder()
        .setRestaurantId(protoUuid(restaurant))
        .setEmail(email)
        .build()

    // ---- what happens at a restaurant ---------------------------------------

    @Test
    fun `whoever opens a restaurant owns it, once`() {
        val email = email()
        val user = register(email)
        val restaurant = UUID.randomUUID()
        val event =
            envelope(
                "restaurant.created",
                RestaurantCreated
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurant))
                    .setOwnerUserId(user.profile.id)
                    .build(),
            )

        repeat(2) { consumer.handle(event) }

        assertEquals(listOf("OWNER"), rolesAt(login(email, PASSWORD), restaurant))
        assertEquals(1, published("role.assigned", user))
    }

    @Test
    fun `leaving the staff takes the roles there, and nowhere else`() {
        val email = email()
        val user = register(email)
        val here = UUID.randomUUID()
        val elsewhere = UUID.randomUUID()
        grant(user, "SERVER", here)
        grant(user, "HOST", here)
        grant(user, "SERVER", elsewhere)
        val event =
            envelope(
                "staff.deactivated",
                StaffDeactivated
                    .newBuilder()
                    .setRestaurantId(protoUuid(here))
                    .setUserId(user.profile.id)
                    .build(),
            )

        repeat(2) { consumer.handle(event) }

        val after = login(email, PASSWORD)
        assertEquals(emptyList(), rolesAt(after, here))
        assertEquals(listOf("SERVER"), rolesAt(after, elsewhere))
        assertEquals(2, published("role.revoked", user))
    }

    @Test
    fun `an owner who leaves the rota still owns the place, and the last one cannot be removed`() {
        val restaurant = UUID.randomUUID()
        val owner = staff("OWNER", restaurant)
        consumer.handle(
            envelope(
                "staff.deactivated",
                StaffDeactivated
                    .newBuilder()
                    .setRestaurantId(protoUuid(restaurant))
                    .setUserId(owner.profile.id)
                    .build(),
            ),
        )
        val revoke =
            RevokeRoleRequest
                .newBuilder()
                .setUserId(owner.profile.id)
                .setRoleKey("OWNER")
                .setScopeType("RESTAURANT")
                .setScopeId(protoUuid(restaurant))
                .build()

        assertEquals(Status.Code.ALREADY_EXISTS, refused { revokeRole(revoke, bearer(owner)) }.code)

        grant(register(), "OWNER", restaurant)
        call { revokeRole(revoke, bearer(owner)) }
    }

    // ---- signing in ---------------------------------------------------------

    @Test
    fun `a stranger who keeps guessing is slowed down, and the owner is not`() {
        val email = email()
        register(email)

        val stranger = List(7) { refused { authenticate(loginRequest(email, "pogresna-1", ip = "198.51.100.20")) }.code }

        assertEquals(List(5) { Status.Code.UNAUTHENTICATED } + List(2) { Status.Code.RESOURCE_EXHAUSTED }, stranger)
        call { authenticate(loginRequest(email, PASSWORD)) }
    }

    @Test
    fun `whoever slowed themselves down can still choose a new password and use it`() {
        val email = email()
        register(email)
        repeat(6) { refused { authenticate(loginRequest(email, "pogresna-1")) } }
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, refused { authenticate(loginRequest(email, PASSWORD)) }.code)

        jdbc
            .sql(
                "UPDATE credential SET updated_at = now() WHERE user_id = (SELECT id FROM user_account WHERE email = :email)",
            ).param("email", email)
            .update()

        call { authenticate(loginRequest(email, PASSWORD)) }
    }

    @Test
    fun `an address without an account answers like one that has one`() {
        val known = email().also { register(it) }
        val answers =
            listOf(known, email()).map { address -> List(7) { refused { authenticate(loginRequest(address, "pogresna-1")) }.code } }

        assertEquals(answers[0], answers[1])
        assertEquals(Status.Code.RESOURCE_EXHAUSTED, answers[0].last())
    }

    @Test
    fun `an account that was switched off cannot sign in or carry on`() {
        val email = email()
        val tokens = register(email)
        jdbc
            .sql("UPDATE user_account SET status = 'DISABLED' WHERE email = :email")
            .param("email", email)
            .update()

        assertEquals(Status.Code.UNAUTHENTICATED, refused { authenticate(loginRequest(email, PASSWORD)) }.code)
        val request = RefreshRequest.newBuilder().setRefreshToken(tokens.refreshToken).build()
        assertEquals(Status.Code.UNAUTHENTICATED, refused { refresh(request) }.code)
    }

    // ---- housekeeping ---------------------------------------------------------

    @Test
    fun `an old signing key is replaced and stays published for a while`() {
        val before = call { getJwks(Empty.getDefaultInstance()) }.keysList.map { it.kid }
        housekeeping.rotateSigningKey()
        assertEquals(before, call { getJwks(Empty.getDefaultInstance()) }.keysList.map { it.kid }, "not old enough yet")
        val tokens = register()
        jdbc.sql("UPDATE signing_key SET created_at = now() - interval '91 days'").update()

        housekeeping.rotateSigningKey()

        val after = call { getJwks(Empty.getDefaultInstance()) }.keysList.map { it.kid }
        assertEquals(before.size + 1, after.size)
        assertTrue(after.containsAll(before))
        call { getMe(Empty.getDefaultInstance(), bearer(tokens)) }
    }

    @Test
    fun `tokens that ran out are thrown away`() {
        val email = email()
        val tokens = register(email)
        jdbc
            .sql("UPDATE refresh_token SET expires_at = now() - interval '1 day' WHERE user_id = :user")
            .param("user", UUID.fromString(tokens.profile.id.value))
            .update()

        housekeeping.purge()

        val left =
            jdbc
                .sql("SELECT count(*) FROM refresh_token WHERE user_id = :user")
                .param("user", UUID.fromString(tokens.profile.id.value))
                .query(Int::class.java)
                .single()
        assertEquals(0, left)
    }

    // ---- helpers --------------------------------------------------------------

    private fun staff(
        role: String,
        restaurant: UUID,
    ): AuthTokens {
        val email = email()
        grant(register(email), role, restaurant)
        return login(email, PASSWORD)
    }

    private fun grant(
        user: AuthTokens,
        role: String,
        restaurant: UUID,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO user_role_assignment (id, user_id, role_id, scope_type, scope_id)
                VALUES (:id, :user, (SELECT id FROM role WHERE key = :role), 'RESTAURANT', :scope)
                """.trimIndent(),
            ).param("id", UUID.randomUUID())
            .param("user", UUID.fromString(user.profile.id.value))
            .param("role", role)
            .param("scope", restaurant)
            .update()
    }

    private fun confirm(email: String) {
        jdbc
            .sql("UPDATE user_account SET email_verified = true WHERE email = :email")
            .param("email", email)
            .update()
    }

    private fun rolesAt(
        tokens: AuthTokens,
        restaurant: UUID,
    ): List<String> =
        tokens.profile.scopesList
            .firstOrNull { it.restaurantId.value == restaurant.toString() }
            ?.rolesList
            .orEmpty()

    private fun published(
        type: String,
        user: AuthTokens,
    ): Int =
        jdbc
            .sql("SELECT count(*) FROM outbox_event WHERE event_type = :type AND aggregate_id = :id")
            .param("type", type)
            .param("id", UUID.fromString(user.profile.id.value))
            .query(Int::class.java)
            .single()

    private fun envelope(
        type: String,
        payload: Message,
    ): EventEnvelope =
        EventEnvelope
            .newBuilder()
            .setEventId(protoUuid(UUID.randomUUID()))
            .setEventType(type)
            .setPayload(ProtoAny.pack(payload))
            .build()

    private fun protoUuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    /** Where the messages would have gone. */
    @Primary
    @Component
    class Mailbox : AccountMailer {
        private val messages = CopyOnWriteArrayList<AccountEmail>()

        override fun send(email: AccountEmail) {
            messages += email
        }

        fun of(address: String) = messages.filter { it.to == address }

        fun clear(address: String) = messages.removeIf { it.to == address }

        /** Messages are written in the background, so they take a moment to appear. */
        fun waitFor(
            address: String,
            subject: String,
        ): AccountEmail {
            val deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos()
            while (System.nanoTime() < deadline) {
                of(address).firstOrNull { subject in it.subject }?.let { return it }
                Thread.sleep(20)
            }
            error("nothing called '$subject' arrived for $address")
        }

        fun settle() = Thread.sleep(1500)
    }

    private fun AccountEmail.token(): String = LINK.find(html)!!.groupValues[1]

    companion object {
        private const val SCHEMA = "account_it"

        /** 256 bits in base64url, after the hash sign. */
        private val LINK = Regex("#([A-Za-z0-9_-]{43})\"")
        private const val PASSWORD = "kajmak2026sir"
        private const val NEW_PASSWORD = "ajvar2027ljuti"

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") {
                val url = Containers.postgres.jdbcUrl
                val separator = if ('?' in url) "&" else "?"
                "$url${separator}currentSchema=$SCHEMA,public"
            }
            registry.add("spring.datasource.username") { Containers.postgres.username }
            registry.add("spring.datasource.password") { Containers.postgres.password }
            registry.add("spring.flyway.default-schema") { SCHEMA }
            registry.add("spring.flyway.create-schemas") { true }
            registry.add("reservario.security.key-encryption-secret") { "for-these-tests-and-nothing-else-0123456789" }
            registry.add("reservario.grpc.port") { 0 }
        }
    }
}
