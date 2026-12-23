package com.reservario.ordering.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.sql.SqlArrays
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.Timestamp
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class MenuItemView(
    val id: UUID,
    val sectionId: UUID,
    val sku: String?,
    val name: String,
    val description: String?,
    val price: BigDecimal,
    val taxPercent: BigDecimal,
    val allergens: List<String>,
    val tags: List<String>,
    val prepStation: String?,
    val available: Boolean,
    val displayOrder: Int,
    val status: String,
    /**
     * The choices this item requires or offers.
     *
     * Carried on the item because a till has to render them beside it. The service already
     * enforced these when a line was added — a pljeskavica with no doneness is refused — so
     * without them in the view the only way to discover a required group was to have the
     * order rejected, which made such items unorderable through any client.
     */
    val modifierGroups: List<ModifierGroupView> = emptyList(),
)

data class ModifierGroupView(
    val id: UUID,
    val name: String,
    val minSelect: Int,
    val maxSelect: Int,
    val options: List<ModifierOptionView>,
)

data class ModifierOptionView(
    val id: UUID,
    val name: String,
    val priceDelta: BigDecimal,
)

data class MenuSectionView(
    val id: UUID,
    val name: String,
    val displayOrder: Int,
    val items: List<MenuItemView>,
)

data class MenuView(
    val id: UUID,
    val restaurantId: UUID,
    val name: String,
    val status: String,
    val priceListName: String?,
    val sections: List<MenuSectionView>,
)

/** Everything that changes the menu, plus the read that assembles it for a moment in time. */
@Repository
class MenuAdminRepository(
    private val jdbc: JdbcClient,
    private val menu: MenuRepository,
) {
    /** Creates a menu, or updates the one already carrying that name. See [upsertTaxRate]. */
    fun upsertMenu(
        restaurantId: UUID,
        id: UUID?,
        name: String,
        status: String,
    ): UUID {
        requireNotForeign(Owned.MENU, restaurantId, id)
        val conflict = if (id == null) "(restaurant_id, name)" else "(id)"
        return jdbc
            .sql(
                """
                INSERT INTO menu (id, restaurant_id, name, status) VALUES (:id, :restaurant, :name, :status)
                ON CONFLICT $conflict DO UPDATE SET name = excluded.name, status = excluded.status
                RETURNING id
                """.trimIndent(),
            ).param("id", id ?: Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("name", name)
            .param("status", status)
            .query(UUID::class.java)
            .single()
    }

    fun upsertSection(
        restaurantId: UUID,
        menuId: UUID,
        id: UUID?,
        name: String,
        displayOrder: Int,
    ): UUID {
        requireOwned(Owned.MENU, restaurantId, menuId)
        requireNotForeign(Owned.SECTION, restaurantId, id)
        val sectionId = id ?: Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO menu_section (id, menu_id, name, display_order)
                VALUES (:id, :menu, :name, :order)
                ON CONFLICT (id) DO UPDATE SET name = excluded.name, display_order = excluded.display_order
                """.trimIndent(),
            ).param("id", sectionId)
            .param("menu", menuId)
            .param("name", name)
            .param("order", displayOrder)
            .update()
        return sectionId
    }

    @Suppress("LongParameterList")
    fun upsertItem(
        restaurantId: UUID,
        sectionId: UUID,
        id: UUID?,
        sku: String?,
        name: String,
        description: String?,
        taxRateId: UUID?,
        allergens: List<String>,
        tags: List<String>,
        prepStation: String?,
        displayOrder: Int,
        modifierGroupIds: List<UUID>,
    ): UUID {
        requireOwned(Owned.SECTION, restaurantId, sectionId)
        taxRateId?.let { requireOwned(Owned.TAX_RATE, restaurantId, it) }
        modifierGroupIds.forEach { requireOwned(Owned.MODIFIER_GROUP, restaurantId, it) }
        requireNotForeign(Owned.ITEM, restaurantId, id)
        val itemId = id ?: Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO menu_item (id, section_id, restaurant_id, sku, name, description, tax_rate_id,
                                       allergens, tags, prep_station, display_order)
                VALUES (:id, :section, :restaurant, :sku, :name, :description, :tax,
                        :allergens, :tags, :station, :order)
                ON CONFLICT (id) DO UPDATE
                SET section_id = excluded.section_id, sku = excluded.sku, name = excluded.name,
                    description = excluded.description, tax_rate_id = excluded.tax_rate_id,
                    allergens = excluded.allergens, tags = excluded.tags,
                    prep_station = excluded.prep_station, display_order = excluded.display_order
                """.trimIndent(),
            ).param("id", itemId)
            .param("section", sectionId)
            .param("restaurant", restaurantId)
            .param("sku", sku)
            .param("name", name)
            .param("description", description)
            .param("tax", taxRateId)
            .param("allergens", allergens.toTypedArray())
            .param("tags", tags.toTypedArray())
            .param("station", prepStation)
            .param("order", displayOrder)
            .update()

        jdbc.sql("DELETE FROM menu_item_modifier_group WHERE menu_item_id = :id").param("id", itemId).update()
        modifierGroupIds.forEach { groupId ->
            jdbc
                .sql("INSERT INTO menu_item_modifier_group (menu_item_id, group_id) VALUES (:item, :group)")
                .param("item", itemId)
                .param("group", groupId)
                .update()
        }
        return itemId
    }

    fun setAvailability(
        restaurantId: UUID,
        itemId: UUID,
        available: Boolean,
    ) {
        requireOwned(Owned.ITEM, restaurantId, itemId)
        jdbc
            .sql("UPDATE menu_item SET available = :available WHERE id = :id")
            .param("id", itemId)
            .param("available", available)
            .update()
    }

    /** Retiring keeps the row: an order line from last night still points at it. */
    fun retireItem(
        restaurantId: UUID,
        itemId: UUID,
    ) {
        requireOwned(Owned.ITEM, restaurantId, itemId)
        jdbc.sql("UPDATE menu_item SET status = 'RETIRED', available = false WHERE id = :id").param("id", itemId).update()
    }

    /** Creates a price list, or updates the one already carrying that name. See [upsertTaxRate]. */
    fun upsertPriceList(
        restaurantId: UUID,
        id: UUID?,
        name: String,
        priority: Int,
        from: LocalDate?,
        to: LocalDate?,
    ): UUID {
        requireNotForeign(Owned.PRICE_LIST, restaurantId, id)
        val conflict = if (id == null) "(restaurant_id, name)" else "(id)"
        return jdbc
            .sql(
                """
                INSERT INTO price_list (id, restaurant_id, name, priority, active_from, active_to)
                VALUES (:id, :restaurant, :name, :priority, :from, :to)
                ON CONFLICT $conflict DO UPDATE
                SET name = excluded.name, priority = excluded.priority,
                    active_from = excluded.active_from, active_to = excluded.active_to
                RETURNING id
                """.trimIndent(),
            ).param("id", id ?: Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("name", name)
            .param("priority", priority)
            .param("from", from?.let(java.sql.Date::valueOf))
            .param("to", to?.let(java.sql.Date::valueOf))
            .query(UUID::class.java)
            .single()
    }

    /**
     * Sets a price from a moment onwards.
     *
     * The previous price is closed rather than overwritten, so a receipt issued yesterday can
     * still be explained by the prices that were in force yesterday.
     */
    fun setPrice(
        restaurantId: UUID,
        itemId: UUID,
        priceListId: UUID,
        amount: BigDecimal,
        from: Instant,
    ) {
        requireOwned(Owned.ITEM, restaurantId, itemId)
        requireOwned(Owned.PRICE_LIST, restaurantId, priceListId)
        jdbc
            .sql(
                """
                UPDATE menu_item_price SET valid_to = :from
                WHERE menu_item_id = :item AND price_list_id = :list AND valid_to IS NULL AND valid_from < :from
                """.trimIndent(),
            ).param("item", itemId)
            .param("list", priceListId)
            .param("from", Timestamp.from(from))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO menu_item_price (id, menu_item_id, price_list_id, amount, valid_from)
                VALUES (:id, :item, :list, :amount, :from)
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("item", itemId)
            .param("list", priceListId)
            .param("amount", amount)
            .param("from", Timestamp.from(from))
            .update()
    }

    fun upsertModifierGroup(
        restaurantId: UUID,
        id: UUID?,
        name: String,
        minSelect: Int,
        maxSelect: Int,
        options: List<Triple<UUID?, String, BigDecimal>>,
    ): UUID {
        requireNotForeign(Owned.MODIFIER_GROUP, restaurantId, id)
        options.forEach { (optionId) -> requireNotForeign(Owned.MODIFIER_OPTION, restaurantId, optionId) }
        val groupId = id ?: Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO modifier_group (id, restaurant_id, name, min_select, max_select)
                VALUES (:id, :restaurant, :name, :min, :max)
                ON CONFLICT (id) DO UPDATE
                SET name = excluded.name, min_select = excluded.min_select, max_select = excluded.max_select
                """.trimIndent(),
            ).param("id", groupId)
            .param("restaurant", restaurantId)
            .param("name", name)
            .param("min", minSelect)
            .param("max", maxSelect)
            .update()

        options.forEachIndexed { index, (optionId, optionName, delta) ->
            jdbc
                .sql(
                    """
                    INSERT INTO modifier_option (id, group_id, name, price_delta, display_order)
                    VALUES (:id, :group, :name, :delta, :order)
                    ON CONFLICT (id) DO UPDATE
                    SET name = excluded.name, price_delta = excluded.price_delta, display_order = excluded.display_order
                    """.trimIndent(),
                ).param("id", optionId ?: Uuid7.generate())
                .param("group", groupId)
                .param("name", optionName)
                .param("delta", delta)
                .param("order", index)
                .update()
        }
        return groupId
    }

    /**
     * Creates a tax rate, or updates the one already carrying that name.
     *
     * Two conflict targets, chosen by what the caller knows. With an id it means "change
     * *this* rate", which may include renaming it. Without one it means "the restaurant's
     * PDV 20%, whatever its id is" — and matching on the natural key is the only way to
     * honour that, because a caller who has never seen this restaurant's rates cannot
     * supply a uuid and there is no endpoint that would tell them one.
     *
     * Conflicting only on `id` made this an upsert that could not be called twice: the
     * second call generated a fresh uuid, inserted a second `PDV 20%`, and met
     * `UNIQUE (restaurant_id, name)` as a 500.
     */
    fun upsertTaxRate(
        restaurantId: UUID,
        id: UUID?,
        name: String,
        percent: BigDecimal,
        isDefault: Boolean,
    ): UUID {
        requireNotForeign(Owned.TAX_RATE, restaurantId, id)
        val conflict = if (id == null) "(restaurant_id, name)" else "(id)"
        return jdbc
            .sql(
                """
                INSERT INTO tax_rate (id, restaurant_id, name, percent, is_default)
                VALUES (:id, :restaurant, :name, :percent, :isDefault)
                ON CONFLICT $conflict DO UPDATE
                SET name = excluded.name, percent = excluded.percent, is_default = excluded.is_default
                RETURNING id
                """.trimIndent(),
            ).param("id", id ?: Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("name", name)
            .param("percent", percent)
            .param("isDefault", isDefault)
            .query(UUID::class.java)
            // The returned id is the existing row's when the name already existed, not the
            // one we would have generated — the caller needs the real one to price against.
            .single()
    }

    /** The menu as it stands at [at], with each item's price already resolved. */
    fun view(
        restaurantId: UUID,
        menuId: UUID?,
        at: Instant,
        includeUnavailable: Boolean,
    ): MenuView {
        val header = header(restaurantId, menuId)
        val bare = itemsOf(restaurantId, header.id, at, includeUnavailable)
        val groups = modifierGroupsFor(bare.map { it.id })
        val items = bare.map { it.copy(modifierGroups = groups[it.id].orEmpty()) }.groupBy { it.sectionId }
        return MenuView(
            id = header.id,
            restaurantId = restaurantId,
            name = header.name,
            status = header.status,
            priceListName = menu.activePriceListName(restaurantId, at),
            sections = sectionsOf(header.id, items),
        )
    }

    /**
     * What an id in a request can name, and how to find the restaurant it belongs to.
     *
     * The caller's permission is checked for the restaurant they *say* they are working in.
     * These ids are the other half: without them, that restaurant and somebody else's item
     * would together be enough to change the item.
     */
    private enum class Owned(
        val label: String,
        val ownerQuery: String,
    ) {
        MENU("menu", "SELECT restaurant_id FROM menu WHERE id = :id"),
        SECTION(
            "menu section",
            "SELECT m.restaurant_id FROM menu_section s JOIN menu m ON m.id = s.menu_id WHERE s.id = :id",
        ),
        ITEM("menu item", "SELECT restaurant_id FROM menu_item WHERE id = :id"),
        PRICE_LIST("price list", "SELECT restaurant_id FROM price_list WHERE id = :id"),
        TAX_RATE("tax rate", "SELECT restaurant_id FROM tax_rate WHERE id = :id"),
        MODIFIER_GROUP("modifier group", "SELECT restaurant_id FROM modifier_group WHERE id = :id"),
        MODIFIER_OPTION(
            "modifier option",
            "SELECT g.restaurant_id FROM modifier_option o JOIN modifier_group g ON g.id = o.group_id WHERE o.id = :id",
        ),
    }

    private fun ownerOf(
        kind: Owned,
        id: UUID,
    ): UUID? =
        jdbc
            .sql(kind.ownerQuery)
            .param("id", id)
            .query(UUID::class.java)
            .optional()
            .orElse(null)

    /** For a row that must exist already. Somebody else's is "not found": its existence is theirs too. */
    private fun requireOwned(
        kind: Owned,
        restaurantId: UUID,
        id: UUID,
    ) {
        if (ownerOf(kind, id) != restaurantId) throw DomainError.NotFound(kind.label, id.toString())
    }

    /** For an upsert, where an id nobody has used yet is a new row rather than a mistake. */
    private fun requireNotForeign(
        kind: Owned,
        restaurantId: UUID,
        id: UUID?,
    ) {
        val owner = id?.let { ownerOf(kind, it) } ?: return
        if (owner != restaurantId) throw DomainError.NotFound(kind.label, id.toString())
    }

    private data class MenuHeader(
        val id: UUID,
        val name: String,
        val status: String,
    )

    private fun header(
        restaurantId: UUID,
        menuId: UUID?,
    ): MenuHeader =
        jdbc
            .sql(
                """
                SELECT * FROM menu
                WHERE restaurant_id = :restaurant
                  AND (CAST(:menu AS uuid) IS NULL OR id = CAST(:menu AS uuid))
                  AND status = 'ACTIVE'
                ORDER BY name LIMIT 1
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("menu", menuId)
            .query { rs, _ ->
                MenuHeader(rs.getObject("id", UUID::class.java), rs.getString("name"), rs.getString("status"))
            }.optional()
            .orElseThrow { DomainError.NotFound("menu", restaurantId.toString()) }

    private fun itemsOf(
        restaurantId: UUID,
        menuId: UUID,
        at: Instant,
        includeUnavailable: Boolean,
    ): List<MenuItemView> =
        jdbc
            .sql(
                """
                SELECT i.*, coalesce(t.percent, 0) AS tax_percent
                FROM menu_item i
                JOIN menu_section s ON s.id = i.section_id
                LEFT JOIN tax_rate t ON t.id = i.tax_rate_id
                WHERE s.menu_id = :menu AND i.status = 'ACTIVE'
                  AND (:includeUnavailable OR i.available)
                ORDER BY i.display_order, i.name
                """.trimIndent(),
            ).param("menu", menuId)
            .param("includeUnavailable", includeUnavailable)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                MenuItemView(
                    id = id,
                    sectionId = rs.getObject("section_id", UUID::class.java),
                    sku = rs.getString("sku"),
                    name = rs.getString("name"),
                    description = rs.getString("description"),
                    price = menu.priceAt(restaurantId, id, at) ?: BigDecimal.ZERO,
                    taxPercent = rs.getBigDecimal("tax_percent"),
                    allergens = (rs.getArray("allergens")?.array as? Array<*>)?.map { it.toString() }.orEmpty(),
                    tags = (rs.getArray("tags")?.array as? Array<*>)?.map { it.toString() }.orEmpty(),
                    prepStation = rs.getString("prep_station"),
                    available = rs.getBoolean("available"),
                    displayOrder = rs.getInt("display_order"),
                    status = rs.getString("status"),
                )
            }.list()

    /**
     * Every item's modifier groups, in two queries rather than one join per item.
     *
     * A join across items, groups and options multiplies rows against each other; loading
     * the two collections separately and stitching them keeps the cost flat in the number of
     * items rather than in their product.
     */
    private fun modifierGroupsFor(itemIds: List<UUID>): Map<UUID, List<ModifierGroupView>> {
        if (itemIds.isEmpty()) return emptyMap()

        val links =
            jdbc
                .sql(
                    """
                    SELECT m.menu_item_id, g.id, g.name, g.min_select, g.max_select
                    FROM menu_item_modifier_group m
                    JOIN modifier_group g ON g.id = m.group_id
                    WHERE m.menu_item_id = ANY (CAST(:items AS uuid[]))
                    ORDER BY g.name
                    """.trimIndent(),
                ).param("items", SqlArrays.uuids(itemIds))
                .query { rs, _ ->
                    rs.getObject("menu_item_id", UUID::class.java) to
                        ModifierGroupView(
                            id = rs.getObject("id", UUID::class.java),
                            name = rs.getString("name"),
                            minSelect = rs.getInt("min_select"),
                            maxSelect = rs.getInt("max_select"),
                            options = emptyList(),
                        )
                }.list()
        if (links.isEmpty()) return emptyMap()

        val optionsByGroup =
            jdbc
                .sql(
                    """
                    SELECT id, group_id, name, price_delta FROM modifier_option
                    WHERE group_id = ANY (CAST(:groups AS uuid[]))
                    ORDER BY name
                    """.trimIndent(),
                ).param("groups", SqlArrays.uuids(links.map { it.second.id }.distinct()))
                .query { rs, _ ->
                    rs.getObject("group_id", UUID::class.java) to
                        ModifierOptionView(
                            id = rs.getObject("id", UUID::class.java),
                            name = rs.getString("name"),
                            priceDelta = rs.getBigDecimal("price_delta"),
                        )
                }.list()
                .groupBy({ it.first }, { it.second })

        return links
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, groups) -> groups.map { it.copy(options = optionsByGroup[it.id].orEmpty()) } }
    }

    private fun sectionsOf(
        menuId: UUID,
        items: Map<UUID, List<MenuItemView>>,
    ): List<MenuSectionView> =
        jdbc
            .sql("SELECT * FROM menu_section WHERE menu_id = :menu ORDER BY display_order, name")
            .param("menu", menuId)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                MenuSectionView(id, rs.getString("name"), rs.getInt("display_order"), items[id].orEmpty())
            }.list()
}
