package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.LineModifier
import com.reservario.ordering.domain.PriceList
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.sql.SqlArrays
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
    /** Null when no list in force prices it. */
    val price: BigDecimal?,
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
    private val houses: HouseReplica,
) {
    fun priceLists(restaurantId: UUID): List<PriceList> =
        jdbc
            .sql("SELECT * FROM price_list WHERE restaurant_id = :restaurant ORDER BY priority DESC, name")
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                PriceList(
                    id = rs.getObject("id", UUID::class.java),
                    name = rs.getString("name"),
                    priority = rs.getInt("priority"),
                    activeFrom = rs.getDate("active_from")?.toLocalDate(),
                    activeTo = rs.getDate("active_to")?.toLocalDate(),
                    weekdayMask = rs.getObject("weekday_mask")?.let { (it as Number).toInt() },
                    startsAt = rs.getTime("starts_at")?.toLocalTime(),
                    endsAt = rs.getTime("ends_at")?.toLocalTime(),
                    status = rs.getString("status"),
                )
            }.list()

    /** The lists that apply at a moment by the restaurant's own clock, the winner first. */
    fun listsInForce(
        restaurantId: UUID,
        at: Instant,
    ): List<PriceList> = PriceList.inForce(priceLists(restaurantId), at.atZone(houses.house(restaurantId).timezone).toLocalDateTime())

    /**
     * What each item costs at a moment. An item with no price then is not in the answer.
     *
     * The highest-priority list in force that prices the item wins, and within it the most
     * recent price that had already started. That is what makes a lunch menu or a happy hour a
     * matter of configuration rather than of code.
     */
    fun pricesAt(
        lists: List<PriceList>,
        itemIds: Collection<UUID>,
        at: Instant,
    ): Map<UUID, BigDecimal> {
        if (lists.isEmpty() || itemIds.isEmpty()) return emptyMap()
        return jdbc
            .sql(
                """
                SELECT DISTINCT ON (p.menu_item_id) p.menu_item_id, p.amount
                FROM menu_item_price p
                WHERE p.menu_item_id = ANY(CAST(:items AS uuid[]))
                  AND p.price_list_id = ANY(CAST(:lists AS uuid[]))
                  AND p.valid_from <= :at
                  AND (p.valid_to IS NULL OR p.valid_to > :at)
                ORDER BY p.menu_item_id, array_position(CAST(:lists AS uuid[]), p.price_list_id), p.valid_from DESC, p.id DESC
                """.trimIndent(),
            ).param("items", SqlArrays.uuids(itemIds))
            .param("lists", SqlArrays.uuids(lists.map { it.id }))
            .param("at", Timestamp.from(at))
            .query { rs, _ -> rs.getObject("menu_item_id", UUID::class.java) to rs.getBigDecimal("amount") }
            .list()
            .toMap()
    }

    /** When a price that is already written down next starts or stops, if one does. */
    fun nextPriceChange(
        restaurantId: UUID,
        after: Instant,
    ): Instant? =
        jdbc
            .sql(
                """
                SELECT min(moment) FROM (
                    SELECT unnest(ARRAY[p.valid_from, p.valid_to]) AS moment
                    FROM menu_item_price p JOIN price_list l ON l.id = p.price_list_id
                    WHERE l.restaurant_id = :restaurant
                ) changes WHERE moment > :after
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("after", Timestamp.from(after))
            .query { rs, _ -> rs.getTimestamp(1) }
            .list()
            .firstOrNull()
            ?.toInstant()

    private fun item(
        restaurantId: UUID,
        itemId: UUID,
        at: Instant,
    ): PricedItem? =
        jdbc
            .sql(
                """
                SELECT i.id, i.section_id, i.name, i.available, i.status, $TAX_PERCENT AS tax_percent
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
                    price = null,
                    taxPercent = rs.getBigDecimal("tax_percent"),
                    available = rs.getBoolean("available"),
                    status = rs.getString("status"),
                )
            }.optional()
            .orElse(null)
            ?.let { it.copy(price = pricesAt(listsInForce(restaurantId, at), listOf(itemId), at)[itemId]) }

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
        if (item.price == null) throw DomainError.Conflict("${item.name} nema cenu u ovom trenutku")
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
                    WHERE m.menu_item_id = :item AND o.status = 'ACTIVE' AND o.id = ANY(CAST(:ids AS uuid[]))
                    """.trimIndent(),
                ).param("item", itemId)
                .param("ids", SqlArrays.uuids(optionIds))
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
                    SELECT g.id, g.name, g.min_select, g.max_select
                    FROM menu_item_modifier_group m
                    JOIN modifier_group g ON g.id = m.group_id
                    WHERE m.menu_item_id = :item AND g.status = 'ACTIVE'
                    """.trimIndent(),
                ).param("item", itemId)
                .query { rs, _ ->
                    ModifierRule(
                        groupId = rs.getObject("id", UUID::class.java),
                        name = rs.getString("name"),
                        minSelect = rs.getInt("min_select"),
                        maxSelect = rs.getInt("max_select"),
                    )
                }.list()

        val byGroup = chosen.groupBy { it.groupId }
        groups.forEach { rule ->
            val count = byGroup[rule.groupId]?.size ?: 0
            if (count == 0 && rule.minSelect > 0) {
                throw DomainError.Invalid("modifiers", "Izaberite: ${rule.name}")
            }
            if (count < rule.minSelect) {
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
    )

    companion object {
        /** The item's own rate, else the one the restaurant charges by default. */
        const val TAX_PERCENT =
            "coalesce(t.percent, (SELECT d.percent FROM tax_rate d WHERE d.restaurant_id = i.restaurant_id AND d.is_default), 0)"
    }
}
