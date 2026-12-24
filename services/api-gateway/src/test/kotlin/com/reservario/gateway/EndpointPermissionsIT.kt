package com.reservario.gateway

import org.junit.jupiter.api.Tag
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webtestclient.autoconfigure.AutoConfigureWebTestClient
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.springframework.test.web.reactive.server.WebTestClient
import org.springframework.web.reactive.result.method.annotation.RequestMappingHandlerMapping
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Every address the gateway serves, and who may use it.
 *
 * Written out by hand on purpose: an endpoint added without a line here fails, so somebody has
 * to say who it is for.
 */
@Tag("integration")
@AutoConfigureWebTestClient
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@Import(TestIdentityConfiguration::class)
class EndpointPermissionsIT {
    @Autowired
    private lateinit var client: WebTestClient

    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private lateinit var mappings: RequestMappingHandlerMapping

    private data class Endpoint(
        val method: String,
        val path: String,
    )

    private val expected: Map<Endpoint, String> =
        TABLE.trim().lines().associate { line ->
            val (method, path, who) = line.trim().split(Regex(" +"))
            Endpoint(method, path) to who
        }

    /** An address with something plausible in place of every variable. */
    private fun Endpoint.address(): String =
        path
            .replace("{courseNo}", "1")
            .replace("{date}", "2026-09-12")
            .replace(Regex("""\{\w+}"""), Fakes.restaurantId.toString()) + QUERY

    private fun ask(
        endpoint: Endpoint,
        token: String?,
    ) = client
        .method(HttpMethod.valueOf(endpoint.method))
        .uri(endpoint.address())
        .contentType(MediaType.APPLICATION_JSON)
        .header("X-Forwarded-For", "203.0.113.50")
        .headers { headers -> token?.let { headers.setBearerAuth(it) } }
        .bodyValue("{}")
        .exchange()

    @Test
    fun `every endpoint is on the list and the list has nothing else`() {
        val served =
            mappings.handlerMethods
                .filterValues { it.beanType.packageName.startsWith("com.reservario") }
                .keys
                .flatMap { info ->
                    info.methodsCondition.methods.flatMap { method ->
                        info.patternsCondition.patterns.map { Endpoint(method.name, it.patternString) }
                    }
                }.toSet()

        assertEquals(expected.keys, served)
    }

    @Test
    fun `without a token only what is for anyone answers`() {
        val wrong =
            expected
                .filterValues { it != ANYONE }
                .filterKeys { ask(it, token = null).returnResult().status != HttpStatus.UNAUTHORIZED }

        assertEquals(emptyMap(), wrong)
    }

    @Test
    fun `an account that works nowhere is refused everything that needs a permission, and told which`() {
        val guest = TestIdentity.token()

        val wrong =
            expected
                .filterValues { it != ANYONE && it != SIGNED_IN }
                .mapValues { (endpoint, permission) ->
                    val answer = ask(endpoint, guest).returnResult(String::class.java)
                    val body = answer.responseBody.blockFirst().orEmpty()
                    if (answer.status == HttpStatus.FORBIDDEN && "\"$permission\"" in body) null else "${answer.status} $body"
                }.filterValues { it != null }

        assertEquals(emptyMap(), wrong)
    }

    companion object {
        private const val ANYONE = "anyone"
        private const val SIGNED_IN = "signed-in"
        private const val QUERY = "?date=2026-09-12&from=2026-09-12&to=2026-09-13&partySize=2&available=true&requested=true"

        private const val TABLE = """
            GET    /api/me/permissions  signed-in
            GET    /api/notifications  signed-in
            GET    /api/notifications/unread-count  signed-in
            POST   /api/notifications/{id}/read  signed-in
            POST   /api/notifications/read-all  signed-in
            GET    /api/restaurants/{restaurantId}/users  user:manage
            POST   /api/restaurants/{restaurantId}/users/lookup  staff:manage
            POST   /api/restaurants/{restaurantId}/users/roles  user:manage
            DELETE /api/restaurants/{restaurantId}/users/roles  user:manage
            POST   /api/auth/register  anyone
            POST   /api/auth/login  anyone
            POST   /api/auth/refresh  anyone
            POST   /api/auth/logout  anyone
            POST   /api/auth/logout-everywhere  signed-in
            POST   /api/auth/password/forgotten  anyone
            POST   /api/auth/password/reset  anyone
            POST   /api/auth/password/change  signed-in
            POST   /api/auth/email/send-link  signed-in
            POST   /api/auth/email/change  signed-in
            PUT    /api/auth/me  signed-in
            POST   /api/auth/email/verify  anyone
            GET    /api/auth/me  signed-in
            GET    /api/restaurants/{restaurantId}/events  reservation:read
            GET    /api/restaurants/{restaurantId}/menu  anyone
            GET    /api/restaurants/{restaurantId}/menu/setup  menu:manage
            PUT    /api/restaurants/{restaurantId}/menu  menu:manage
            PUT    /api/restaurants/{restaurantId}/menu/{menuId}/sections  menu:manage
            DELETE /api/restaurants/{restaurantId}/menu/sections/{sectionId}  menu:manage
            PUT    /api/restaurants/{restaurantId}/menu/items  menu:manage
            POST   /api/restaurants/{restaurantId}/menu/items/{itemId}/availability  order:modify
            DELETE /api/restaurants/{restaurantId}/menu/items/{itemId}  menu:manage
            PUT    /api/restaurants/{restaurantId}/menu/price-lists  price:manage
            POST   /api/restaurants/{restaurantId}/menu/prices  price:manage
            GET    /api/restaurants/{restaurantId}/menu/price-lists/{priceListId}/prices  menu:manage
            DELETE /api/restaurants/{restaurantId}/menu/modifier-groups/{groupId}  menu:manage
            PUT    /api/restaurants/{restaurantId}/menu/modifier-groups  menu:manage
            PUT    /api/restaurants/{restaurantId}/menu/tax-rates  price:manage
            GET    /api/restaurants/{restaurantId}/availability  anyone
            GET    /api/restaurants/{restaurantId}/day-grid  reservation:read
            POST   /api/restaurants/{restaurantId}/holds  anyone
            DELETE /api/restaurants/{restaurantId}/holds  anyone
            POST   /api/restaurants/{restaurantId}/reservations  anyone
            GET    /api/restaurants/{restaurantId}/reservations  reservation:read
            GET    /api/me/reservations  signed-in
            GET    /api/reservations/{idOrCode}  signed-in
            POST   /api/reservations/lookup  anyone
            PUT    /api/reservations/{id}  anyone
            POST   /api/reservations/{id}/cancel  anyone
            POST   /api/reservations/{id}/seat  signed-in
            POST   /api/reservations/{id}/complete  signed-in
            POST   /api/reservations/{id}/no-show  signed-in
            POST   /api/reservations/{id}/reinstate  signed-in
            POST   /api/reservations/{id}/table-ready  signed-in
            POST   /api/restaurants/{restaurantId}/walk-ins  reservation:seat
            POST   /api/reservations/{id}/tables  signed-in
            POST   /api/restaurants/{restaurantId}/blocks  table:manage
            DELETE /api/restaurants/{restaurantId}/blocks/{occupancyId}  table:manage
            GET    /api/restaurants/{restaurantId}/guests  reservation:read
            PUT    /api/restaurants/{restaurantId}/guests  reservation:modify
            GET    /api/restaurants  anyone
            GET    /api/restaurants/mine  signed-in
            GET    /api/restaurants/{idOrSlug}  anyone
            POST   /api/restaurants  signed-in
            PUT    /api/restaurants/{restaurantId}  restaurant:write
            GET    /api/restaurants/{restaurantId}/floor-plan  anyone
            PUT    /api/restaurants/{restaurantId}/areas  floorplan:manage
            DELETE /api/restaurants/{restaurantId}/areas/{areaId}  floorplan:manage
            PUT    /api/restaurants/{restaurantId}/tables  floorplan:manage
            POST   /api/restaurants/{restaurantId}/tables/{tableId}/status  table:manage
            DELETE /api/restaurants/{restaurantId}/tables/{tableId}  floorplan:manage
            POST   /api/restaurants/{restaurantId}/tables/{tableId}/split  table:manage
            POST   /api/restaurants/{restaurantId}/tables/{tableId}/unsplit  table:manage
            PUT    /api/restaurants/{restaurantId}/combinations  floorplan:manage
            DELETE /api/restaurants/{restaurantId}/combinations/{combinationId}  floorplan:manage
            GET    /api/restaurants/{restaurantId}/photos  anyone
            GET    /api/restaurants/{restaurantId}/photos/{photoId}  anyone
            POST   /api/restaurants/{restaurantId}/photos  restaurant:write
            DELETE /api/restaurants/{restaurantId}/photos/{photoId}  restaurant:write
            GET    /api/restaurants/{restaurantId}/schedule/plans  schedule:read
            PUT    /api/restaurants/{restaurantId}/schedule/plans  schedule:write:template
            PUT    /api/restaurants/{restaurantId}/schedule/plans/{planId}/rules  schedule:write:template
            DELETE /api/restaurants/{restaurantId}/schedule/rules/{ruleId}  schedule:write:template
            GET    /api/restaurants/{restaurantId}/schedule/turn-times  schedule:read
            PUT    /api/restaurants/{restaurantId}/schedule/turn-times  schedule:write:template
            GET    /api/restaurants/{restaurantId}/days/{date}  anyone
            GET    /api/restaurants/{restaurantId}/days  anyone
            POST   /api/restaurants/{restaurantId}/days/{date}/override  schedule:override:future
            DELETE /api/restaurants/{restaurantId}/days/{date}/override  schedule:override:future
            POST   /api/restaurants/{restaurantId}/days/today  schedule:write:today
            POST   /api/restaurants/{restaurantId}/schedule/preview  schedule:read
            POST   /api/restaurants/{restaurantId}/schedule/materialize  schedule:write:template
            GET    /api/restaurants/{restaurantId}/sessions  order:create
            GET    /api/restaurants/{restaurantId}/sessions/{sessionId}  order:create
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/bill-request  order:create
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/close  payment:take
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/lines  order:create
            PUT    /api/restaurants/{restaurantId}/sessions/{sessionId}/lines/{lineId}  order:modify
            DELETE /api/restaurants/{restaurantId}/sessions/{sessionId}/lines/{lineId}  order:void
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/courses/{courseNo}/fire  order:modify
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/lines/{lineId}/serve  order:modify
            GET    /api/restaurants/{restaurantId}/sessions/{sessionId}/bills  order:create
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/bills/split  bill:split
            POST   /api/restaurants/{restaurantId}/sessions/{sessionId}/bills/{billId}/discount  discount:apply
            DELETE /api/restaurants/{restaurantId}/sessions/{sessionId}/discounts/{discountId}  discount:apply
            POST   /api/restaurants/{restaurantId}/payments/{paymentId}/refund  payment:refund
            POST   /api/restaurants/{restaurantId}/bills/{billId}/payments  payment:take
            POST   /api/restaurants/{restaurantId}/bills/{billId}/receipt  receipt:issue
            GET    /api/restaurants/{restaurantId}/bills/{billId}/receipt  receipt:issue
            POST   /api/restaurants/{restaurantId}/bills/{billId}/receipt/reprint  receipt:reprint
            GET    /api/restaurants/{restaurantId}/receipts  receipt:issue
            GET    /api/restaurants/{restaurantId}/billing-settings  order:create
            PUT    /api/restaurants/{restaurantId}/billing-settings  price:manage
            GET    /api/restaurants/{restaurantId}/takings  report:view
            GET    /api/restaurants/{restaurantId}/staff  staff:read
            PUT    /api/restaurants/{restaurantId}/staff  staff:manage
            DELETE /api/restaurants/{restaurantId}/staff/{staffId}  staff:manage
            PUT    /api/restaurants/{restaurantId}/sections  assignment:manage
            DELETE /api/restaurants/{restaurantId}/sections/{sectionId}  assignment:manage
            GET    /api/restaurants/{restaurantId}/shifts/mine  signed-in
            POST   /api/restaurants/{restaurantId}/shifts  shift:manage
            POST   /api/restaurants/{restaurantId}/shifts/publish  shift:manage
            DELETE /api/restaurants/{restaurantId}/shifts/{shiftId}  shift:manage
            POST   /api/restaurants/{restaurantId}/assignments  assignment:manage
            DELETE /api/restaurants/{restaurantId}/assignments/{assignmentId}  assignment:manage
            GET    /api/restaurants/{restaurantId}/roster  staff:read
            GET    /api/restaurants/{restaurantId}/timeline  timeline:read
            GET    /api/restaurants/{restaurantId}/timeline/{streamType}/{streamId}  timeline:read
            GET    /api/restaurants/{restaurantId}/timeline/search  timeline:read
        """

        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) = Fakes.serve(registry)
    }
}
