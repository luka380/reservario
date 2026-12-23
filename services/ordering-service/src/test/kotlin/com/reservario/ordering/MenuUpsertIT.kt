package com.reservario.ordering

import com.reservario.ordering.domain.PriceList
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.MenuAdminRepository
import com.reservario.ordering.infrastructure.MenuHeader
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * An upsert has to be callable twice.
 *
 * These rows carry a natural key — a restaurant's `PDV 20%`, its `Redovne cene` — and the
 * upserts conflicted only on the surrogate id. The second call by name therefore generated
 * a fresh uuid, inserted a duplicate, and met the unique constraint as an unexplained 500.
 * A caller who has never seen this restaurant's tax rates cannot supply a uuid, and no
 * endpoint would tell them one, so matching by name is the only way to honour the request
 * they actually made.
 */
@Tag("integration")
class MenuUpsertIT {
    private val dataSource = Containers.migrated("menu_upsert_it", "classpath:db/shared", "classpath:db/migration")
    private val jdbc = JdbcClient.create(dataSource)
    private val menus = MenuAdminRepository(jdbc, MenuRepository(jdbc, HouseReplica(jdbc)), HouseReplica(jdbc))
    private val restaurantId = UUID.randomUUID()

    @Test
    fun `naming the same tax rate twice updates it rather than failing`() {
        val first = menus.upsertTaxRate(restaurantId, null, "PDV 20%", BigDecimal("20.00"), isDefault = true)
        val second = menus.upsertTaxRate(restaurantId, null, "PDV 20%", BigDecimal("10.00"), isDefault = true)

        assertEquals(first, second, "the second call must find the existing rate, not make a new one")
        assertEquals(
            BigDecimal("10.00"),
            jdbc
                .sql("SELECT percent FROM tax_rate WHERE id = :id")
                .param("id", first)
                .query(BigDecimal::class.java)
                .single(),
        )
    }

    @Test
    fun `an explicit id still updates that row, including renaming it`() {
        val id = menus.upsertTaxRate(restaurantId, null, "PDV 10%", BigDecimal("10.00"), isDefault = false)

        val renamed = menus.upsertTaxRate(restaurantId, id, "Snižena stopa", BigDecimal("10.00"), isDefault = false)

        assertEquals(id, renamed)
        assertEquals(
            "Snižena stopa",
            jdbc
                .sql("SELECT name FROM tax_rate WHERE id = :id")
                .param("id", id)
                .query(String::class.java)
                .single(),
        )
    }

    @Test
    fun `two restaurants may each have their own rate of the same name`() {
        val other = UUID.randomUUID()

        val mine = menus.upsertTaxRate(restaurantId, null, "PDV 20%", BigDecimal("20.00"), isDefault = true)
        val theirs = menus.upsertTaxRate(other, null, "PDV 20%", BigDecimal("20.00"), isDefault = true)

        assertNotEquals(mine, theirs, "the natural key is scoped to a restaurant, not global")
    }

    /**
     * The choices a till has to render.
     *
     * The menu view never returned them, so an item with a required group could not be
     * ordered by any client: the sheet had nothing to show, and adding the line without a
     * choice was refused by the very rule the client could not see.
     */
    @Test
    fun `an item carries the modifier groups a till must offer`() {
        val menu = TestMenu(jdbc).also { it.seed() }

        val view = menus.view(menu.restaurantId, MenuHeader(menu.menuId, "Glavni meni", "ACTIVE"), Instant.now())
        val withGroups = view.sections.flatMap { it.items }.filter { it.modifierGroups.isNotEmpty() }

        assertTrue(withGroups.isNotEmpty(), "the seeded menu has an item with modifiers")
        val group = withGroups.first().modifierGroups.first()
        assertTrue(group.options.isNotEmpty(), "a group with no options is a choice nobody can make")
        assertTrue(group.name.isNotBlank())
    }

    @Test
    fun `naming the same menu twice updates it`() {
        val first = menus.upsertMenu(restaurantId, null, "Stalni jelovnik", "DRAFT")
        val second = menus.upsertMenu(restaurantId, null, "Stalni jelovnik", "ACTIVE")

        assertEquals(first, second)
        assertEquals(
            "ACTIVE",
            jdbc
                .sql("SELECT status FROM menu WHERE id = :id")
                .param("id", first)
                .query(String::class.java)
                .single(),
        )
    }

    @Test
    fun `naming the same price list twice updates it`() {
        val first = menus.upsertPriceList(restaurantId, null, PriceList(UUID.randomUUID(), "Redovne cene", 10))
        val second = menus.upsertPriceList(restaurantId, null, PriceList(UUID.randomUUID(), "Redovne cene", 20))

        assertEquals(first, second)
        assertEquals(
            20,
            jdbc
                .sql("SELECT priority FROM price_list WHERE id = :id")
                .param("id", first)
                .query(Int::class.java)
                .single(),
        )
    }

    /**
     * Permission is checked against the restaurant in the request, so an id from somewhere
     * else has to be refused here: otherwise a manager could reprice a competitor's menu by
     * naming their own restaurant and the other one's item.
     */
    @Test
    fun `another restaurant's menu cannot be changed by naming its ids`() {
        val theirs = TestMenu(jdbc).also { it.seed() }
        val item = theirs.item("Pljeskavica")
        val before = menus.view(theirs.restaurantId, MenuHeader(theirs.menuId, "Glavni meni", "ACTIVE"), Instant.now())

        assertFailsWith<DomainError.NotFound> { menus.setAvailability(restaurantId, item, available = false) }
        assertFailsWith<DomainError.NotFound> { menus.retireItem(restaurantId, item) }
        assertFailsWith<DomainError.NotFound> {
            menus.setPrice(restaurantId, item, theirs.priceListId, BigDecimal.ONE, Instant.now())
        }
        assertFailsWith<DomainError.NotFound> { menus.upsertSection(restaurantId, theirs.menuId, null, "Tuđe", 1) }
        assertFailsWith<DomainError.NotFound> {
            menus.upsertMenu(restaurantId, theirs.menuId, "Preuzeto", "ACTIVE")
        }
        assertFailsWith<DomainError.NotFound> {
            menus.upsertTaxRate(restaurantId, theirs.pdv20, "Preuzeto", BigDecimal.ZERO, isDefault = false)
        }
        assertFailsWith<DomainError.NotFound> {
            menus.upsertPriceList(restaurantId, theirs.priceListId, PriceList(theirs.priceListId, "Preuzeto", 1))
        }

        val after = menus.view(theirs.restaurantId, MenuHeader(theirs.menuId, "Glavni meni", "ACTIVE"), Instant.now())
        assertEquals(before, after)
    }

    @Test
    fun `an item of one's own can be taken off, repriced and retired`() {
        val menu = TestMenu(jdbc).also { it.seed() }
        val item = menu.item("Pljeskavica")

        menus.setAvailability(menu.restaurantId, item, available = false)
        menus.setPrice(menu.restaurantId, item, menu.priceListId, BigDecimal("650.00"), Instant.now())
        menus.retireItem(menu.restaurantId, item)

        assertEquals(
            "RETIRED",
            jdbc
                .sql("SELECT status FROM menu_item WHERE id = :id")
                .param("id", item)
                .query(String::class.java)
                .single(),
        )
    }
}
