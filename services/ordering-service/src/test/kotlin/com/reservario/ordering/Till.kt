package com.reservario.ordering

import com.reservario.ordering.application.BillPricing
import com.reservario.ordering.application.BillingAppService
import com.reservario.ordering.application.MenuAppService
import com.reservario.ordering.application.OrderAppService
import com.reservario.ordering.application.ReceiptAppService
import com.reservario.ordering.application.ReportAppService
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.MenuAdminRepository
import com.reservario.ordering.infrastructure.MenuProjection
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.ordering.infrastructure.OrderingEventPublisher
import com.reservario.ordering.infrastructure.OrderingEvents
import com.reservario.ordering.infrastructure.ReportRepository
import com.reservario.ordering.infrastructure.SessionRepository
import com.reservario.ordering.infrastructure.SessionTable
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionCatalog
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.platform.security.RestaurantScope
import com.reservario.platform.testing.Containers
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.time.Clock
import java.util.UUID

/** One restaurant's till, wired the way the service wires it, on a database of its own. */
class Till(
    schema: String,
    val clock: Clock = Clock.systemUTC(),
) {
    val dataSource = Containers.migrated(schema, "classpath:db/shared", "classpath:db/migration")
    val jdbc: JdbcClient = JdbcClient.create(dataSource)
    val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    val json = jacksonObjectMapper()

    private val catalog =
        PermissionCatalog { role ->
            when (role) {
                "MANAGER" -> setOf("*")
                "HOST" -> setOf("reservation:seat")
                "SERVER" -> setOf("order:create", "order:modify", "payment:take", "receipt:issue", "bill:split")
                else -> emptySet()
            }
        }
    private val permissions = PermissionEvaluator(catalog)

    val houses = HouseReplica(jdbc)
    val sessions = SessionRepository(jdbc)
    val prices = MenuRepository(jdbc, houses)
    val menuAdmin = MenuAdminRepository(jdbc, prices, houses)
    val billing = BillingRepository(jdbc)
    private val events = OrderingEventPublisher(OrderingEvents(OutboxRepository(jdbc), clock))

    val orders = OrderAppService(sessions, billing, prices, permissions, events, transactions, clock)
    private val pricing = BillPricing(billing)
    val bills = BillingAppService(billing, sessions, pricing, permissions, events, transactions, clock)
    val receipts = ReceiptAppService(billing, sessions, pricing, houses, permissions, events, transactions, json, clock)
    val reports = ReportAppService(ReportRepository(jdbc), houses, permissions)

    lateinit var menu: TestMenu
        private set

    fun menus(mongo: MongoTemplate) =
        MenuAppService(
            menuAdmin,
            prices,
            MenuProjection(menuAdmin, prices, houses, mongo),
            houses,
            permissions,
            transactions,
            clock,
        )

    fun reset() {
        TestMenu.truncate(jdbc)
        menu = TestMenu(jdbc).also { it.seed() }
    }

    fun token(
        role: String,
        restaurantId: UUID = menu.restaurantId,
    ) = AccessToken(
        subject = UUID.randomUUID(),
        sessionId = UUID.randomUUID(),
        displayName = if (role == "MANAGER") "Jelena Ilić" else "Marko Petrović",
        scopes = listOf(RestaurantScope(restaurantId, setOf(role))),
        permVersion = 1,
    )

    fun open(
        label: String = "T12",
        guests: Int = 3,
    ): UUID =
        orders
            .open(
                restaurantId = menu.restaurantId,
                reservationId = null,
                tables = listOf(SessionTable(UUID.randomUUID(), label)),
                guestCount = guests,
                openedBy = UUID.randomUUID(),
            ).id

    fun published(): List<String> =
        jdbc
            .sql("SELECT event_type FROM outbox_event ORDER BY id")
            .query(String::class.java)
            .list()
            .filterNotNull()
}
