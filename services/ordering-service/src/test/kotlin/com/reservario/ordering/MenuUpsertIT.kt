package com.reservario.ordering

import com.reservario.ordering.infrastructure.MenuAdminRepository
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.springframework.jdbc.core.simple.JdbcClient
import java.math.BigDecimal
import java.util.UUID
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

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
    private val menus = MenuAdminRepository(jdbc, MenuRepository(jdbc))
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
        val first = menus.upsertPriceList(restaurantId, null, "Redovne cene", 10, null, null)
        val second = menus.upsertPriceList(restaurantId, null, "Redovne cene", 20, null, null)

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
}
