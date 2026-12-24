package com.reservario.ordering

import com.reservario.ordering.config.OrderingConfiguration
import com.reservario.ordering.domain.MenuItemSpec
import com.reservario.ordering.domain.ModifierGroupSpec
import com.reservario.ordering.domain.ModifierOptionSpec
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.PriceList
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.MenuAdminRepository
import com.reservario.ordering.infrastructure.MenuDocument
import com.reservario.ordering.infrastructure.MenuHeader
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Tag
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory
import org.springframework.data.mongodb.core.convert.DefaultDbRefResolver
import org.springframework.data.mongodb.core.convert.MappingMongoConverter
import org.springframework.data.mongodb.core.mapping.MongoMappingContext
import org.springframework.jdbc.core.simple.JdbcClient
import org.testcontainers.mongodb.MongoDBContainer
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The menu as a manager edits it and a guest reads it, with the copy in MongoDB in between. */
@Tag("integration")
class MenuAppIT {
    /** A Wednesday, noon in Belgrade. */
    private val clock = MovableClock(Instant.parse("2027-03-10T11:00:00Z"))
    private val till = Till("menu_app_it", clock)
    private val mongo = mongoTemplate("menu_app_it")
    private val menus = till.menus(mongo)
    private val restaurant get() = till.menu.restaurantId
    private val manager get() = till.token("MANAGER")
    private val waiter get() = till.token("SERVER")

    @BeforeEach
    fun seed() {
        clock.now = Instant.parse("2027-03-10T11:00:00Z")
        till.reset()
        // The fixture's prices began yesterday by the real clock, which may be after the test's.
        till.jdbc.sql("UPDATE menu_item_price SET valid_from = '2027-01-01T00:00:00Z'").update()
    }

    private fun guestView() = menus.view(null, restaurant, null, null, everything = false)

    private fun price(name: String): BigDecimal? =
        guestView()
            .sections
            .flatMap { it.items }
            .firstOrNull { it.name == name }
            ?.price

    private fun item(name: String = "Ćevapi") =
        MenuItemSpec(id = null, sectionId = till.menu.sectionId, sku = null, name = name, description = null, taxRateId = null)

    @Test
    fun `a guest sees the menu without signing in, and only what can be ordered`() {
        menus.upsertItem(manager, restaurant, item("Bez cene"))
        menus.setAvailability(waiter, restaurant, till.menu.item("Vino 0.75"), available = false)

        assertEquals(
            listOf("Pljeskavica", "Šopska salata"),
            guestView()
                .sections
                .flatMap { it.items }
                .map { it.name }
                .sorted(),
        )
        assertEquals(
            4,
            menus
                .view(waiter, restaurant, null, null, everything = true)
                .sections
                .flatMap { it.items }
                .size,
        )
        assertFailsWith<DomainError.Unauthenticated> { menus.view(null, restaurant, null, null, everything = true) }
    }

    @Test
    fun `happy hour starts and ends by itself, whatever was stored before`() {
        val list =
            menus.upsertPriceList(
                manager,
                restaurant,
                null,
                PriceList(UUID(0, 0), "Srećni sat", 10, startsAt = LocalTime.of(17, 0), endsAt = LocalTime.of(19, 0)),
            )
        menus.setPrice(manager, restaurant, till.menu.item("Vino 0.75"), list.id, BigDecimal("1800.00"), null)
        assertEquals(Money.of("2400.00"), price("Vino 0.75"))

        clock.now = Instant.parse("2027-03-10T16:00:00Z")
        assertEquals(Money.of("1800.00"), price("Vino 0.75"))
        assertEquals(Money.of("600.00"), price("Pljeskavica"), "a list that does not name a dish leaves it alone")

        clock.now = Instant.parse("2027-03-10T18:00:00Z")
        assertEquals(Money.of("2400.00"), price("Vino 0.75"))
    }

    @Test
    fun `a price set for later begins then, and one set now does not disturb it`() {
        val dish = till.menu.item("Pljeskavica")
        menus.setPrice(manager, restaurant, dish, till.menu.priceListId, BigDecimal("700.00"), Instant.parse("2027-03-11T00:00:00Z"))
        menus.setPrice(manager, restaurant, dish, till.menu.priceListId, BigDecimal("650.00"), null)

        assertEquals(Money.of("650.00"), price("Pljeskavica"))
        assertEquals(
            listOf(Money.of("650.00"), Money.of("700.00")),
            menus.prices(manager, restaurant, till.menu.priceListId).filter { it.itemId == dish }.map { it.amount },
        )
        clock.now = Instant.parse("2027-03-11T00:00:00Z")
        assertEquals(Money.of("700.00"), price("Pljeskavica"))
    }

    @Test
    fun `a price cannot be changed in the past or by somebody who may not`() {
        val dish = till.menu.item("Pljeskavica")
        val list = till.menu.priceListId

        assertFailsWith<DomainError.Invalid> {
            menus.setPrice(manager, restaurant, dish, list, BigDecimal.ONE, clock.now.minusSeconds(3600))
        }
        assertFailsWith<DomainError.Invalid> { menus.setPrice(manager, restaurant, dish, list, BigDecimal("-1"), null) }
        assertFailsWith<DomainError.PermissionDenied> { menus.setPrice(waiter, restaurant, dish, list, BigDecimal.ONE, null) }
        assertFailsWith<DomainError.PermissionDenied> { menus.upsertItem(waiter, restaurant, item()) }
        assertFailsWith<DomainError.PermissionDenied> { menus.setup(waiter, restaurant) }
        assertFailsWith<DomainError.PermissionDenied> { menus.setup(till.token("MANAGER", UUID.randomUUID()), restaurant) }
    }

    /** The stored copy has to be exactly what working it out again would give. */
    @Test
    fun `the stored menu is the same as the one it was made from, and is what gets served`() {
        val first = guestView()
        assertEquals(first, guestView())

        val header = MenuHeader(till.menu.menuId, "Glavni meni", "ACTIVE")
        val stored = checkNotNull(mongo.findById("$restaurant:${header.id}", MenuDocument::class.java))
        assertEquals(till.menuAdmin.view(restaurant, header, clock.now), stored.menu)

        // Behind the service's back, so only a stored answer can still say the old name.
        till.jdbc.sql("UPDATE menu_item SET name = 'Promenjeno'").update()
        assertEquals(first, guestView())
    }

    @Test
    fun `every change to a menu is on the next page anybody opens`() {
        guestView()
        val id = menus.upsertItem(manager, restaurant, item())
        menus.setPrice(manager, restaurant, id, till.menu.priceListId, BigDecimal("890.00"), null)
        assertEquals(Money.of("890.00"), price("Ćevapi"))

        menus.setAvailability(waiter, restaurant, id, available = false)
        assertNull(price("Ćevapi"))

        menus.setAvailability(waiter, restaurant, id, available = true)
        menus.retireItem(manager, restaurant, id)
        assertNull(price("Ćevapi"))
    }

    @Test
    fun `the menu is served while MongoDB is away`() {
        val away =
            till.menus(
                MongoTemplate(
                    SimpleMongoClientDatabaseFactory("mongodb://127.0.0.1:1/none?serverSelectionTimeoutMS=200&uuidRepresentation=standard"),
                ),
            )

        assertEquals(
            3,
            away
                .view(null, restaurant, null, null, everything = false)
                .sections
                .flatMap { it.items }
                .size,
        )
    }

    @Test
    fun `an item without a rate of its own is taxed at the restaurant's usual one`() {
        val id = menus.upsertItem(manager, restaurant, item())

        fun tax() =
            menus
                .view(waiter, restaurant, null, null, everything = true)
                .sections
                .flatMap { it.items }
                .first { it.id == id }
                .taxPercent

        assertEquals(0, BigDecimal("20").compareTo(tax()))
        menus.upsertTaxRate(manager, restaurant, till.menu.pdv10, "PDV 10%", BigDecimal.TEN, isDefault = true)

        assertEquals(0, BigDecimal.TEN.compareTo(tax()))
        assertEquals(
            listOf("PDV 10%"),
            menus
                .setup(manager, restaurant)
                .taxRates
                .filter { it.isDefault }
                .map { it.name },
        )
    }

    @Test
    fun `a group is emptied before it goes, and a code is one dish's at a time`() {
        val refused = assertFailsWith<DomainError.Conflict> { menus.retireSection(manager, restaurant, till.menu.sectionId) }
        assertTrue(refused.message.contains("3"))

        val empty = menus.upsertSection(manager, restaurant, till.menu.menuId, null, "Deserti", 2)
        menus.retireSection(manager, restaurant, empty)

        val pie = menus.upsertItem(manager, restaurant, item("Pita").copy(sku = "PIT"))
        assertFailsWith<DomainError.Conflict> { menus.upsertItem(manager, restaurant, item("Pita 2").copy(sku = "PIT")) }
        menus.retireItem(manager, restaurant, pie)
        menus.upsertItem(manager, restaurant, item("Pita 2").copy(sku = "PIT"))
    }

    @Test
    fun `a choice left out of a group is no longer offered`() {
        fun group(vararg options: ModifierOptionSpec) = ModifierGroupSpec(null, "Prilog", 1, 1, options.toList())
        val chips = ModifierOptionSpec(null, "Pomfrit", BigDecimal.ZERO)
        val salad = ModifierOptionSpec(null, "Salata", BigDecimal("50.00"))
        val id = menus.upsertModifierGroup(manager, restaurant, group(chips, salad))

        fun saved() = menus.setup(manager, restaurant).modifierGroups.first { it.id == id }
        val kept = saved().options.first { it.name == "Salata" }

        menus.upsertModifierGroup(
            manager,
            restaurant,
            group(ModifierOptionSpec(kept.id, "Zelena salata", BigDecimal("60.00"))).copy(id = id),
        )
        assertEquals(listOf(kept.id to "Zelena salata"), saved().options.map { it.id to it.name })

        menus.retireModifierGroup(manager, restaurant, id)
        assertTrue(menus.setup(manager, restaurant).modifierGroups.none { it.id == id })
    }

    @Test
    fun `reading a menu costs the same number of queries however long it is`() {
        val counting = CountingDataSource(till.dataSource)
        val jdbc = JdbcClient.create(counting)
        val houses = HouseReplica(jdbc)
        val counted = MenuAdminRepository(jdbc, MenuRepository(jdbc, houses), houses)
        val header = MenuHeader(till.menu.menuId, "Glavni meni", "ACTIVE")
        val before = counting.countStatements { counted.view(restaurant, header, clock.now) }

        repeat(10) { menus.upsertItem(manager, restaurant, item("Jelo $it")) }

        assertEquals(before, counting.countStatements { counted.view(restaurant, header, clock.now) })
    }

    private fun mongoTemplate(
        database: String,
        container: MongoDBContainer = Containers.mongo,
    ): MongoTemplate {
        val address = container.getReplicaSetUrl(database)
        val patience = "serverSelectionTimeoutMS=1000&connectTimeoutMS=1000&socketTimeoutMS=1500&retryReads=false&retryWrites=false"
        val factory = SimpleMongoClientDatabaseFactory("$address?uuidRepresentation=standard&$patience")
        val conversions = OrderingConfiguration().mongoConversions()
        val context = MongoMappingContext().apply { setSimpleTypeHolder(conversions.simpleTypeHolder) }
        val converter =
            MappingMongoConverter(DefaultDbRefResolver(factory), context).apply {
                setCustomConversions(conversions)
                afterPropertiesSet()
            }
        return MongoTemplate(factory, converter)
    }

    @Test
    fun `the menu is still there while MongoDB does not answer`() {
        val container = Containers.ownMongo()
        val menus = till.menus(mongoTemplate("menu_outage_it", container))
        val before = menus.view(null, restaurant, null, null, everything = false)

        Containers.whileHung(container) {
            val start = Instant.now()

            assertEquals(before, menus.view(null, restaurant, null, null, everything = false))
            val took = Duration.between(start, Instant.now())
            assertTrue(took < Duration.ofSeconds(5), "took $took")
        }
        container.stop()
    }
}
