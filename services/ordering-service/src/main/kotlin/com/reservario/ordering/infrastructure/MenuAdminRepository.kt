package com.reservario.ordering.infrastructure

import com.reservario.ordering.domain.MenuItemSpec
import com.reservario.ordering.domain.ModifierGroupSpec
import com.reservario.ordering.domain.PriceList
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.sql.SqlArrays
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.math.BigDecimal
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class MenuItemView(
    val id: UUID,
    val sectionId: UUID,
    val sku: String?,
    val name: String,
    val description: String?,
    /** Null when nothing in force prices it, which also means it cannot be ordered. */
    val price: BigDecimal?,
    val taxPercent: BigDecimal,
    val taxRateId: UUID?,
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
    val currency: String,
    val sections: List<MenuSectionView>,
) {
    /** What a guest is shown: nothing that is out today, unpriced, or an empty heading. */
    fun forGuests(): MenuView =
        copy(
            sections =
                sections
                    .map { section -> section.copy(items = section.items.filter { it.available && it.price != null }) }
                    .filter { it.items.isNotEmpty() },
        )
}

data class MenuHeader(
    val id: UUID,
    val name: String,
    val status: String,
)

data class TaxRateRow(
    val id: UUID,
    val name: String,
    val percent: BigDecimal,
    val isDefault: Boolean,
)

data class ItemPriceRow(
    val itemId: UUID,
    val amount: BigDecimal,
    val currency: String,
    val validFrom: Instant,
)

/** Everything that changes the menu, plus the read that assembles it for a moment in time. */
@Repository
class MenuAdminRepository(
    private val jdbc: JdbcClient,
    private val menu: MenuRepository,
    private val houses: HouseReplica,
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
                ON CONFLICT (id) DO UPDATE
                SET name = excluded.name, display_order = excluded.display_order, menu_id = excluded.menu_id
                """.trimIndent(),
            ).param("id", sectionId)
            .param("menu", menuId)
            .param("name", name)
            .param("order", displayOrder)
            .update()
        return sectionId
    }

    /** Refused while there is anything in it, so that a dish does not vanish by accident. */
    fun retireSection(
        restaurantId: UUID,
        id: UUID,
    ) {
        requireOwned(Owned.SECTION, restaurantId, id)
        val left =
            jdbc
                .sql("SELECT count(*) FROM menu_item WHERE section_id = :id AND status = 'ACTIVE'")
                .param("id", id)
                .query(Int::class.java)
                .single()
        if (left > 0) throw DomainError.Conflict("U grupi još ima jela ($left). Premestite ih ili ih uklonite.")
        jdbc.sql("UPDATE menu_section SET status = 'RETIRED' WHERE id = :id").param("id", id).update()
    }

    fun upsertItem(
        restaurantId: UUID,
        item: MenuItemSpec,
    ): UUID {
        requireOwned(Owned.SECTION, restaurantId, item.sectionId)
        item.taxRateId?.let { requireOwned(Owned.TAX_RATE, restaurantId, it) }
        item.modifierGroupIds.forEach { requireOwned(Owned.MODIFIER_GROUP, restaurantId, it) }
        requireNotForeign(Owned.ITEM, restaurantId, item.id)
        val itemId = item.id ?: Uuid7.generate()
        val written =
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
                    WHERE menu_item.status = 'ACTIVE'
                    """.trimIndent(),
                ).param("id", itemId)
                .param("section", item.sectionId)
                .param("restaurant", restaurantId)
                .param("sku", item.sku)
                .param("name", item.name)
                .param("description", item.description)
                .param("tax", item.taxRateId)
                .param("allergens", item.allergens.toTypedArray())
                .param("tags", item.tags.toTypedArray())
                .param("station", item.prepStation)
                .param("order", item.displayOrder)
                .update()
        // Nothing written means it has been taken off the menu, and stays off.
        if (written == 0) throw DomainError.NotFound(Owned.ITEM.label, itemId.toString())

        jdbc.sql("DELETE FROM menu_item_modifier_group WHERE menu_item_id = :id").param("id", itemId).update()
        item.modifierGroupIds.distinct().forEach { groupId ->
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
        list: PriceList,
    ): UUID {
        requireNotForeign(Owned.PRICE_LIST, restaurantId, id)
        val conflict = if (id == null) "(restaurant_id, name)" else "(id)"
        return jdbc
            .sql(
                """
                INSERT INTO price_list (id, restaurant_id, name, priority, active_from, active_to,
                                        weekday_mask, starts_at, ends_at, status)
                VALUES (:id, :restaurant, :name, :priority, :from, :to, :mask, :starts, :ends, :status)
                ON CONFLICT $conflict DO UPDATE
                SET name = excluded.name, priority = excluded.priority,
                    active_from = excluded.active_from, active_to = excluded.active_to,
                    weekday_mask = excluded.weekday_mask, starts_at = excluded.starts_at, ends_at = excluded.ends_at,
                    status = excluded.status
                RETURNING id
                """.trimIndent(),
            ).param("id", id ?: Uuid7.generate())
            .param("restaurant", restaurantId)
            .param("name", list.name)
            .param("priority", list.priority)
            .param("from", list.activeFrom?.let(java.sql.Date::valueOf))
            .param("to", list.activeTo?.let(java.sql.Date::valueOf))
            .param("mask", list.weekdayMask)
            .param("starts", list.startsAt?.let(java.sql.Time::valueOf))
            .param("ends", list.endsAt?.let(java.sql.Time::valueOf))
            .param("status", list.status)
            .query(UUID::class.java)
            .single()
    }

    /** What a list charges at [at], and everything it is already set to charge after that. */
    fun prices(
        restaurantId: UUID,
        priceListId: UUID,
        at: Instant,
    ): List<ItemPriceRow> {
        requireOwned(Owned.PRICE_LIST, restaurantId, priceListId)
        return jdbc
            .sql(
                """
                SELECT p.menu_item_id, p.amount, p.currency, p.valid_from FROM menu_item_price p
                JOIN menu_item i ON i.id = p.menu_item_id
                WHERE p.price_list_id = :list AND i.status = 'ACTIVE' AND (p.valid_to IS NULL OR p.valid_to > :at)
                ORDER BY p.menu_item_id, p.valid_from
                """.trimIndent(),
            ).param("list", priceListId)
            .param("at", Timestamp.from(at))
            .query { rs, _ ->
                ItemPriceRow(
                    itemId = rs.getObject("menu_item_id", UUID::class.java),
                    amount = rs.getBigDecimal("amount"),
                    currency = rs.getString("currency"),
                    validFrom = rs.getTimestamp("valid_from").toInstant(),
                )
            }.list()
    }

    /**
     * Sets a price from a moment onwards.
     *
     * The previous price is closed rather than overwritten, so a receipt issued yesterday can
     * still be explained by the prices that were in force yesterday. One already set for later
     * still starts when it was meant to.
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
                WHERE menu_item_id = :item AND price_list_id = :list AND valid_from < :from
                  AND (valid_to IS NULL OR valid_to > :from)
                """.trimIndent(),
            ).param("item", itemId)
            .param("list", priceListId)
            .param("from", Timestamp.from(from))
            .update()
        jdbc
            .sql(
                """
                INSERT INTO menu_item_price (id, menu_item_id, price_list_id, amount, currency, valid_from, valid_to)
                SELECT :id, :item, :list, :amount, :currency, :from, min(later.valid_from)
                FROM menu_item_price later
                WHERE later.menu_item_id = :item AND later.price_list_id = :list AND later.valid_from > :from
                """.trimIndent(),
            ).param("id", Uuid7.generate())
            .param("item", itemId)
            .param("list", priceListId)
            .param("amount", amount)
            .param("currency", houses.house(restaurantId).currency)
            .param("from", Timestamp.from(from))
            .update()
    }

    /** The options sent are the options there are: one left out is retired. */
    fun upsertModifierGroup(
        restaurantId: UUID,
        group: ModifierGroupSpec,
    ): UUID {
        requireNotForeign(Owned.MODIFIER_GROUP, restaurantId, group.id)
        val groupId = group.id ?: Uuid7.generate()
        group.options.mapNotNull { it.id }.forEach { optionId ->
            if (ownerOf(Owned.MODIFIER_OPTION, optionId) != restaurantId) {
                throw DomainError.NotFound(Owned.MODIFIER_OPTION.label, optionId.toString())
            }
        }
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
            .param("name", group.name)
            .param("min", group.minSelect)
            .param("max", group.maxSelect)
            .update()

        jdbc.sql("UPDATE modifier_option SET status = 'RETIRED' WHERE group_id = :group").param("group", groupId).update()
        group.options.forEachIndexed { index, option ->
            jdbc
                .sql(
                    """
                    INSERT INTO modifier_option (id, group_id, name, price_delta, display_order)
                    VALUES (:id, :group, :name, :delta, :order)
                    ON CONFLICT (id) DO UPDATE
                    SET name = excluded.name, price_delta = excluded.price_delta,
                        display_order = excluded.display_order, status = 'ACTIVE'
                    WHERE modifier_option.group_id = excluded.group_id
                    """.trimIndent(),
                ).param("id", option.id ?: Uuid7.generate())
                .param("group", groupId)
                .param("name", option.name)
                .param("delta", option.priceDelta)
                .param("order", index)
                .update()
        }
        return groupId
    }

    fun retireModifierGroup(
        restaurantId: UUID,
        id: UUID,
    ) {
        requireOwned(Owned.MODIFIER_GROUP, restaurantId, id)
        jdbc.sql("DELETE FROM menu_item_modifier_group WHERE group_id = :id").param("id", id).update()
        jdbc.sql("UPDATE modifier_group SET status = 'RETIRED' WHERE id = :id").param("id", id).update()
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
        if (isDefault) {
            jdbc
                .sql("UPDATE tax_rate SET is_default = false WHERE restaurant_id = :restaurant AND is_default")
                .param("restaurant", restaurantId)
                .update()
        }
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

    /**
     * The menu as it stands at [at], complete, with each item's price already resolved.
     *
     * Everything on it, priced or not: what a guest does not get to see is [MenuView.forGuests].
     */
    fun view(
        restaurantId: UUID,
        header: MenuHeader,
        at: Instant,
    ): MenuView {
        val lists = menu.listsInForce(restaurantId, at)
        val bare = itemsOf(header.id)
        val prices = menu.pricesAt(lists, bare.map { it.id }, at)
        val groups = modifierGroupsFor(bare.map { it.id })
        val items =
            bare
                .map { it.copy(price = prices[it.id], modifierGroups = groups[it.id].orEmpty()) }
                .groupBy { it.sectionId }
        return MenuView(
            id = header.id,
            restaurantId = restaurantId,
            name = header.name,
            status = header.status,
            priceListName = lists.firstOrNull()?.name,
            currency = houses.house(restaurantId).currency,
            sections = sectionsOf(header.id, items),
        )
    }

    fun menus(restaurantId: UUID): List<MenuHeader> =
        jdbc
            .sql("SELECT id, name, status FROM menu WHERE restaurant_id = :restaurant ORDER BY name")
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                MenuHeader(rs.getObject("id", UUID::class.java), rs.getString("name"), rs.getString("status"))
            }.list()

    fun taxRates(restaurantId: UUID): List<TaxRateRow> =
        jdbc
            .sql("SELECT * FROM tax_rate WHERE restaurant_id = :restaurant ORDER BY percent DESC, name")
            .param("restaurant", restaurantId)
            .query { rs, _ ->
                TaxRateRow(
                    id = rs.getObject("id", UUID::class.java),
                    name = rs.getString("name"),
                    percent = rs.getBigDecimal("percent"),
                    isDefault = rs.getBoolean("is_default"),
                )
            }.list()

    fun modifierGroups(restaurantId: UUID): List<ModifierGroupView> {
        val groups =
            jdbc
                .sql("SELECT * FROM modifier_group WHERE restaurant_id = :restaurant AND status = 'ACTIVE' ORDER BY name")
                .param("restaurant", restaurantId)
                .query { rs, _ -> mapGroup(rs) }
                .list()
        val options = optionsOf(groups.map { it.id })
        return groups.map { it.copy(options = options[it.id].orEmpty()) }
    }

    /** Which version of this restaurant's menu there is now. */
    fun revision(restaurantId: UUID): Long =
        jdbc
            .sql("SELECT revision FROM menu_revision WHERE restaurant_id = :restaurant")
            .param("restaurant", restaurantId)
            .query(Long::class.java)
            .optional()
            .orElse(0L)

    /**
     * Has to be called in the transaction of every change to a menu.
     *
     * It also makes changes to one restaurant's menu take turns, which is why it comes first.
     */
    fun bumpRevision(restaurantId: UUID) {
        jdbc
            .sql(
                """
                INSERT INTO menu_revision (restaurant_id) VALUES (:restaurant)
                ON CONFLICT (restaurant_id) DO UPDATE SET revision = menu_revision.revision + 1
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .update()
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

    private fun itemsOf(menuId: UUID): List<MenuItemView> =
        jdbc
            .sql(
                """
                SELECT i.*, ${MenuRepository.TAX_PERCENT} AS tax_percent
                FROM menu_item i
                JOIN menu_section s ON s.id = i.section_id
                LEFT JOIN tax_rate t ON t.id = i.tax_rate_id
                WHERE s.menu_id = :menu AND s.status = 'ACTIVE' AND i.status = 'ACTIVE'
                ORDER BY i.display_order, i.name
                """.trimIndent(),
            ).param("menu", menuId)
            .query { rs, _ ->
                MenuItemView(
                    id = rs.getObject("id", UUID::class.java),
                    sectionId = rs.getObject("section_id", UUID::class.java),
                    sku = rs.getString("sku"),
                    name = rs.getString("name"),
                    description = rs.getString("description"),
                    price = null,
                    taxPercent = rs.getBigDecimal("tax_percent"),
                    taxRateId = rs.getObject("tax_rate_id", UUID::class.java),
                    allergens = (rs.getArray("allergens")?.array as? Array<*>)?.map { it.toString() }.orEmpty(),
                    tags = (rs.getArray("tags")?.array as? Array<*>)?.map { it.toString() }.orEmpty(),
                    prepStation = rs.getString("prep_station"),
                    available = rs.getBoolean("available"),
                    displayOrder = rs.getInt("display_order"),
                    status = rs.getString("status"),
                )
            }.list()

    private fun mapGroup(rs: ResultSet) =
        ModifierGroupView(
            id = rs.getObject("id", UUID::class.java),
            name = rs.getString("name"),
            minSelect = rs.getInt("min_select"),
            maxSelect = rs.getInt("max_select"),
            options = emptyList(),
        )

    private fun optionsOf(groupIds: List<UUID>): Map<UUID, List<ModifierOptionView>> {
        if (groupIds.isEmpty()) return emptyMap()
        return jdbc
            .sql(
                """
                SELECT id, group_id, name, price_delta FROM modifier_option
                WHERE group_id = ANY (CAST(:groups AS uuid[])) AND status = 'ACTIVE'
                ORDER BY display_order, name
                """.trimIndent(),
            ).param("groups", SqlArrays.uuids(groupIds))
            .query { rs, _ ->
                rs.getObject("group_id", UUID::class.java) to
                    ModifierOptionView(
                        id = rs.getObject("id", UUID::class.java),
                        name = rs.getString("name"),
                        priceDelta = rs.getBigDecimal("price_delta"),
                    )
            }.list()
            .groupBy({ it.first }, { it.second })
    }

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
                    WHERE m.menu_item_id = ANY (CAST(:items AS uuid[])) AND g.status = 'ACTIVE'
                    ORDER BY g.name
                    """.trimIndent(),
                ).param("items", SqlArrays.uuids(itemIds))
                .query { rs, _ -> rs.getObject("menu_item_id", UUID::class.java) to mapGroup(rs) }
                .list()
        if (links.isEmpty()) return emptyMap()

        val options = optionsOf(links.map { it.second.id }.distinct())
        return links
            .groupBy({ it.first }, { it.second })
            .mapValues { (_, groups) -> groups.map { it.copy(options = options[it.id].orEmpty()) } }
    }

    private fun sectionsOf(
        menuId: UUID,
        items: Map<UUID, List<MenuItemView>>,
    ): List<MenuSectionView> =
        jdbc
            .sql("SELECT * FROM menu_section WHERE menu_id = :menu AND status = 'ACTIVE' ORDER BY display_order, name")
            .param("menu", menuId)
            .query { rs, _ ->
                val id = rs.getObject("id", UUID::class.java)
                MenuSectionView(id, rs.getString("name"), rs.getInt("display_order"), items[id].orEmpty())
            }.list()
}
