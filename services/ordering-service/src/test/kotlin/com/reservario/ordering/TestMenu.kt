package com.reservario.ordering

import com.reservario.platform.core.id.Uuid7
import org.springframework.jdbc.core.simple.JdbcClient
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID

/** A small Serbian menu to order from. */
class TestMenu(
    private val jdbc: JdbcClient,
) {
    val restaurantId: UUID = UUID.randomUUID()
    val menuId: UUID = Uuid7.generate()
    val sectionId: UUID = Uuid7.generate()
    val priceListId: UUID = Uuid7.generate()
    val pdv20: UUID = Uuid7.generate()
    val pdv10: UUID = Uuid7.generate()

    private val items = mutableMapOf<String, UUID>()
    private val options = mutableMapOf<String, UUID>()

    fun item(name: String): UUID = items.getValue(name)

    fun option(name: String): UUID = options.getValue(name)

    fun seed() {
        jdbc
            .sql(
                """
                INSERT INTO tax_rate (id, restaurant_id, name, percent, is_default) VALUES
                    (:pdv20, :restaurant, 'PDV 20%', 20, true),
                    (:pdv10, :restaurant, 'PDV 10%', 10, false)
                """.trimIndent(),
            ).param("pdv20", pdv20)
            .param("pdv10", pdv10)
            .param("restaurant", restaurantId)
            .update()

        jdbc
            .sql("INSERT INTO menu (id, restaurant_id, name) VALUES (:id, :restaurant, 'Glavni meni')")
            .param("id", menuId)
            .param("restaurant", restaurantId)
            .update()
        jdbc
            .sql("INSERT INTO menu_section (id, menu_id, name, display_order) VALUES (:id, :menu, 'Jela', 0)")
            .param("id", sectionId)
            .param("menu", menuId)
            .update()
        jdbc
            .sql(
                """
                INSERT INTO price_list (id, restaurant_id, name, priority)
                VALUES (:id, :restaurant, 'Redovne cene', 0)
                """.trimIndent(),
            ).param("id", priceListId)
            .param("restaurant", restaurantId)
            .update()

        addItem("Pljeskavica", "600.00", pdv20)
        addItem("Šopska salata", "330.00", pdv10)
        addItem("Vino 0.75", "2400.00", pdv20)

        val group = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO modifier_group (id, restaurant_id, name, min_select, max_select)
                VALUES (:id, :restaurant, 'Dodaci', 0, 2)
                """.trimIndent(),
            ).param("id", group)
            .param("restaurant", restaurantId)
            .update()
        addOption(group, "Kajmak", "80.00")
        addOption(group, "Ljuto", "0.00")
        jdbc
            .sql("INSERT INTO menu_item_modifier_group (menu_item_id, group_id) VALUES (:item, :group)")
            .param("item", item("Pljeskavica"))
            .param("group", group)
            .update()
    }

    /** A group the guest must choose from, for testing that requirement. */
    fun addRequiredGroup(itemName: String): UUID {
        val group = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO modifier_group (id, restaurant_id, name, min_select, max_select)
                VALUES (:id, :restaurant, 'Prilog', 1, 1)
                """.trimIndent(),
            ).param("id", group)
            .param("restaurant", restaurantId)
            .update()
        addOption(group, "Pomfrit", "0.00")
        addOption(group, "Salata", "0.00")
        jdbc
            .sql("INSERT INTO menu_item_modifier_group (menu_item_id, group_id) VALUES (:item, :group)")
            .param("item", item(itemName))
            .param("group", group)
            .update()
        return group
    }

    fun changePrice(
        itemName: String,
        newPrice: String,
        from: Instant = Instant.now(),
    ) {
        jdbc
            .sql(
                """
                UPDATE menu_item_price SET valid_to = :from
                WHERE menu_item_id = :item AND valid_to IS NULL
                """.trimIndent(),
            ).param("item", item(itemName))
            .param("from", java.sql.Timestamp.from(from))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO menu_item_price (id, menu_item_id, price_list_id, amount, valid_from)
                VALUES (:id, :item, :list, :amount, :from)
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("item", item(itemName))
            .param("list", priceListId)
            .param("amount", BigDecimal(newPrice))
            .param("from", java.sql.Timestamp.from(from))
            .update()
    }

    fun setAvailability(
        itemName: String,
        available: Boolean,
    ) {
        jdbc
            .sql("UPDATE menu_item SET available = :available WHERE id = :id")
            .param("id", item(itemName))
            .param("available", available)
            .update()
    }

    private fun addItem(
        name: String,
        price: String,
        taxRate: UUID,
    ) {
        val id = Uuid7.generate()
        items[name] = id
        jdbc
            .sql(
                """
                INSERT INTO menu_item (id, section_id, restaurant_id, sku, name, tax_rate_id)
                VALUES (:id, :section, :restaurant, :sku, :name, :tax)
                """.trimIndent(),
            ).param("id", id)
            .param("section", sectionId)
            .param("restaurant", restaurantId)
            .param("sku", name.lowercase().replace(" ", "-") + "-" + id.toString().takeLast(4))
            .param("name", name)
            .param("tax", taxRate)
            .update()
        jdbc
            .sql(
                """
                INSERT INTO menu_item_price (id, menu_item_id, price_list_id, amount, valid_from)
                VALUES (:id, :item, :list, :amount, now() - interval '1 day')
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("item", id)
            .param("list", priceListId)
            .param("amount", BigDecimal(price))
            .update()
    }

    private fun addOption(
        groupId: UUID,
        name: String,
        delta: String,
    ) {
        val id = Uuid7.generate()
        options[name] = id
        jdbc
            .sql(
                """
                INSERT INTO modifier_option (id, group_id, name, price_delta)
                VALUES (:id, :group, :name, :delta)
                """.trimIndent(),
            ).param("id", id)
            .param("group", groupId)
            .param("name", name)
            .param("delta", BigDecimal(delta))
            .update()
    }

    companion object {
        fun truncate(jdbc: JdbcClient) {
            jdbc
                .sql(
                    """
                    TRUNCATE receipt, payment, discount, bill_line, bill, order_line_modifier, order_line,
                             pos_order, table_session_unit, table_session, document_sequence,
                             menu_item_modifier_group, modifier_option, modifier_group,
                             menu_item_price, menu_item, menu_section, menu, price_list, tax_rate,
                             menu_revision, billing_settings, rep_restaurant, rep_business_day, refund,
                             outbox_event, processed_event CASCADE
                    """.trimIndent(),
                ).update()
        }
    }
}
