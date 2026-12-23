package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.LineModifier
import com.reservario.ordering.domain.Money
import com.reservario.platform.core.error.DomainError
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class PricedItem(
    val id: UUID,
    val sectionId: UUID,
    val name: String,
    val price: BigDecimal,
    val taxPercent: BigDecimal,
    val available: Boolean,
    val status: String,
)

data class ModifierOptionRow(
    val id: UUID,
    val groupId: UUID,
    val name: String,
    val priceDelta: BigDecimal,
)

@Repository
class MenuRepository(
    private val jdbc: JdbcClient,
) {
    /**
     * The price of an item at a moment.
     *
     * The highest-priority price list whose window contains the moment wins, and within it the
     * most recent price that had already started. That is what makes a lunch menu or a happy
     * hour a matter of configuration rather than of code.
     */
    fun priceAt(
        restaurantId: UUID,
        itemId: UUID,
        at: Instant,
    ): BigDecimal? =
        jdbc
            .sql(
                """
                SELECT p.amount
                FROM menu_item_price p
                JOIN price_list l ON l.id = p.price_list_id
                WHERE p.menu_item_id = :item
                  AND l.restaurant_id = :restaurant
                  AND l.status = 'ACTIVE'
                  AND (l.active_from IS NULL OR l.active_from <= CAST(:at AS date))
                  AND (l.active_to IS NULL OR l.active_to >= CAST(:at AS date))
                  AND p.valid_from <= :at
                  AND (p.valid_to IS NULL OR p.valid_to > :at)
                ORDER BY l.priority DESC, p.valid_from DESC
                LIMIT 1
                """.trimIndent(),
            ).param("item", itemId)
            .param("restaurant", restaurantId)
            .param("at", Timestamp.from(at))
            .query(BigDecimal::class.java)
            .optional()
            .orElse(null)

    fun activePriceListName(
        restaurantId: UUID,
        at: Instant,
    ): String? =
        jdbc
            .sql(
                """
                SELECT name FROM price_list
                WHERE restaurant_id = :restaurant AND status = 'ACTIVE'
                  AND (active_from IS NULL OR active_from <= CAST(:at AS date))
                  AND (active_to IS NULL OR active_to >= CAST(:at AS date))
                ORDER BY priority DESC
                LIMIT 1
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("at", Timestamp.from(at))
            .query(String::class.java)
            .optional()
            .orElse(null)

    fun item(
        restaurantId: UUID,
        itemId: UUID,
        at: Instant,
    ): PricedItem? =
        jdbc
            .sql(
                """
                SELECT i.id, i.section_id, i.name, i.available, i.status,
                       coalesce(t.percent, 0) AS tax_percent
                FROM menu_item i
                LEFT JOIN tax_rate t ON t.id = i.tax_rate_id
                WHERE i.id = :item AND i.restaurant_id = :restaurant
                """.trimIndent(),
            ).param("item", itemId)
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                PricedItem(
                    id = rs.getObject("id", UUID::class.java),
                    sectionId = rs.getObject("section_id", UUID::class.java),
                    name = rs.getString("name"),
                    price = Money.ZERO,
                    taxPercent = rs.getBigDecimal("tax_percent"),
                    available = rs.getBoolean("available"),
                    status = rs.getString("status"),
                )
            }.optional()
            .orElse(null)
            ?.let { it.copy(price = priceAt(restaurantId, itemId, at) ?: return null) }

    fun requireOrderable(
        restaurantId: UUID,
        itemId: UUID,
        at: Instant,
    ): PricedItem {
        val item =
            item(restaurantId, itemId, at)
                ?: throw DomainError.NotFound("menu item", itemId.toString())
        if (item.status != "ACTIVE") throw DomainError.Conflict("${item.name} više nije u ponudi")
        if (!item.available) throw DomainError.Conflict("${item.name} trenutno nije dostupno")
        return item
    }

    /**
     * The options picked for an item, checked against the groups that item offers.
     *
     * An option is only good on the item it is offered with: taken by id alone, a line could
     * carry another dish's extra, or another restaurant's, at that one's price.
     */
    fun chosenModifiers(
        itemId: UUID,
        optionIds: Collection<UUID>,
    ): List<ModifierOptionRow> {
        val wanted = optionIds.toSet()
        val chosen = modifierOptions(itemId, wanted)
        if (chosen.size < wanted.size) {
            throw DomainError.Invalid("modifiers", "Izabrani dodatak ne postoji za ovu stavku")
        }
        validateModifiers(itemId, chosen)
        return chosen
    }

    private fun modifierOptions(
        itemId: UUID,
        optionIds: Set<UUID>,
    ): List<ModifierOptionRow> =
        if (optionIds.isEmpty()) {
            emptyList()
        } else {
            jdbc
                .sql(
                    """
                    SELECT o.id, o.group_id, o.name, o.price_delta
                    FROM modifier_option o
                    JOIN menu_item_modifier_group m ON m.group_id = o.group_id
                    WHERE m.menu_item_id = :item AND o.id = ANY(CAST(:ids AS uuid[]))
                    """.trimIndent(),
                ).param("item", itemId)
                .param("ids", optionIds.joinToString(prefix = "{", postfix = "}"))
                .query { rs, _ ->
                    ModifierOptionRow(
                        id = rs.getObject("id", UUID::class.java),
                        groupId = rs.getObject("group_id", UUID::class.java),
                        name = rs.getString("name"),
                        priceDelta = rs.getBigDecimal("price_delta"),
                    )
                }.list()
        }

    /**
     * Checks the modifier groups an item requires.
     *
     * A pizza that must have a base and may have up to three extras is a rule the guest cannot
     * be allowed to break by accident, and the kitchen should never receive an order that
     * does not say which base.
     */
    private fun validateModifiers(
        itemId: UUID,
        chosen: List<ModifierOptionRow>,
    ) {
        val groups =
            jdbc
                .sql(
                    """
                    SELECT g.id, g.name, g.min_select, g.max_select, m.required
                    FROM menu_item_modifier_group m
                    JOIN modifier_group g ON g.id = m.group_id
                    WHERE m.menu_item_id = :item
                    """.trimIndent(),
                ).param("item", itemId)
                .query { rs, _ ->
                    ModifierRule(
                        groupId = rs.getObject("id", UUID::class.java),
                        name = rs.getString("name"),
                        minSelect = rs.getInt("min_select"),
                        maxSelect = rs.getInt("max_select"),
                        required = rs.getBoolean("required"),
                    )
                }.list()

        val byGroup = chosen.groupBy { it.groupId }
        groups.forEach { rule ->
            val count = byGroup[rule.groupId]?.size ?: 0
            if (rule.required && count < maxOf(rule.minSelect, 1)) {
                throw DomainError.Invalid("modifiers", "Izaberite: ${rule.name}")
            }
            if (count > 0 && count < rule.minSelect) {
                throw DomainError.Invalid("modifiers", "${rule.name}: izaberite bar ${rule.minSelect}")
            }
            if (count > rule.maxSelect) {
                throw DomainError.Invalid("modifiers", "${rule.name}: najviše ${rule.maxSelect}")
            }
        }
    }

    fun toLineModifiers(options: List<ModifierOptionRow>): List<LineModifier> = options.map { LineModifier(it.id, it.name, it.priceDelta) }

    private data class ModifierRule(
        val groupId: UUID,
        val name: String,
        val minSelect: Int,
        val maxSelect: Int,
        val required: Boolean,
    )
}
