package com.reservario.ordering.application

import com.reservario.ordering.domain.MenuItemSpec
import com.reservario.ordering.domain.ModifierGroupSpec
import com.reservario.ordering.domain.PriceList
import com.reservario.ordering.domain.requireField
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.ItemPriceRow
import com.reservario.ordering.infrastructure.MenuAdminRepository
import com.reservario.ordering.infrastructure.MenuHeader
import com.reservario.ordering.infrastructure.MenuProjection
import com.reservario.ordering.infrastructure.MenuRepository
import com.reservario.ordering.infrastructure.MenuView
import com.reservario.ordering.infrastructure.ModifierGroupView
import com.reservario.ordering.infrastructure.TaxRateRow
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.sql.ConstraintViolations
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.util.UUID

/** Everything a menu is put together from, for whoever edits it. */
data class MenuSetup(
    val currency: String,
    val menus: List<MenuHeader>,
    val priceLists: List<PriceList>,
    val taxRates: List<TaxRateRow>,
    val modifierGroups: List<ModifierGroupView>,
)

/** What is on the menu and what it costs. */
@Service
class MenuAppService(
    private val menus: MenuAdminRepository,
    private val prices: MenuRepository,
    private val projection: MenuProjection,
    private val houses: HouseReplica,
    private val permissions: PermissionEvaluator,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
) {
    /**
     * A menu as it stands at a moment.
     *
     * Public: a guest looking at a restaurant's page sees it without signing in. The rest of it
     * — what is out today, what has no price, a menu still being written — is for staff.
     */
    fun view(
        caller: AccessToken?,
        restaurantId: UUID,
        menuId: UUID?,
        at: Instant?,
        everything: Boolean,
    ): MenuView {
        if (everything) {
            permissions.require(caller ?: throw DomainError.Unauthenticated("Prijavite se"), "order:create", restaurantId)
        }
        val header =
            menus
                .menus(restaurantId)
                .filter { it.status == ACTIVE || (everything && menuId != null) }
                .firstOrNull { menuId == null || it.id == menuId }
                ?: throw DomainError.NotFound("menu", (menuId ?: restaurantId).toString())
        val now = Instant.now(clock)
        val menu = if (at == null) projection.current(restaurantId, header, now) else menus.view(restaurantId, header, at)
        return if (everything) menu else menu.forGuests()
    }

    fun setup(
        caller: AccessToken,
        restaurantId: UUID,
    ): MenuSetup {
        permissions.require(caller, MANAGE_MENU, restaurantId)
        return MenuSetup(
            currency = houses.house(restaurantId).currency,
            menus = menus.menus(restaurantId),
            priceLists = prices.priceLists(restaurantId),
            taxRates = menus.taxRates(restaurantId),
            modifierGroups = menus.modifierGroups(restaurantId),
        )
    }

    fun upsertMenu(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID?,
        name: String,
        status: String,
    ): MenuHeader =
        editing(caller, MANAGE_MENU, restaurantId) {
            requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Ime menija je obavezno")
            requireField(status in MENU_STATUSES, "status", "Nepoznat status: $status")
            val saved =
                ConstraintViolations.translating("menu_restaurant_id_name_key", "Meni '$name' već postoji") {
                    menus.upsertMenu(restaurantId, id, name, status)
                }
            MenuHeader(saved, name, status)
        }

    fun upsertSection(
        caller: AccessToken,
        restaurantId: UUID,
        menuId: UUID,
        id: UUID?,
        name: String,
        displayOrder: Int,
    ): UUID =
        editing(caller, MANAGE_MENU, restaurantId) {
            requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Naziv grupe je obavezan")
            menus.upsertSection(restaurantId, menuId, id, name, displayOrder)
        }

    fun retireSection(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) = editing(caller, MANAGE_MENU, restaurantId) { menus.retireSection(restaurantId, id) }

    fun upsertItem(
        caller: AccessToken,
        restaurantId: UUID,
        item: MenuItemSpec,
    ): UUID =
        editing(caller, MANAGE_MENU, restaurantId) {
            item.validate()
            ConstraintViolations.translating("ux_item_sku", "Šifru '${item.sku}' već ima drugo jelo") {
                menus.upsertItem(restaurantId, item)
            }
        }

    /** Whoever takes orders may say that something has run out, not only whoever writes the menu. */
    fun setAvailability(
        caller: AccessToken,
        restaurantId: UUID,
        itemId: UUID,
        available: Boolean,
    ) {
        val permission = if (permissions.has(caller, MANAGE_MENU, restaurantId)) MANAGE_MENU else "order:modify"
        editing(caller, permission, restaurantId) { menus.setAvailability(restaurantId, itemId, available) }
    }

    fun retireItem(
        caller: AccessToken,
        restaurantId: UUID,
        itemId: UUID,
    ) = editing(caller, MANAGE_MENU, restaurantId) { menus.retireItem(restaurantId, itemId) }

    fun upsertModifierGroup(
        caller: AccessToken,
        restaurantId: UUID,
        group: ModifierGroupSpec,
    ): UUID =
        editing(caller, MANAGE_MENU, restaurantId) {
            group.validate()
            menus.upsertModifierGroup(restaurantId, group)
        }

    fun retireModifierGroup(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) = editing(caller, MANAGE_MENU, restaurantId) { menus.retireModifierGroup(restaurantId, id) }

    fun upsertTaxRate(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID?,
        name: String,
        percent: BigDecimal,
        isDefault: Boolean,
    ): UUID =
        editing(caller, MANAGE_MENU, restaurantId) {
            requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Naziv stope je obavezan")
            requireField(percent.signum() >= 0 && percent <= HUNDRED, "percent", "Stopa mora biti od 0 do 100")
            ConstraintViolations.translating("tax_rate_restaurant_id_name_key", "Stopa '$name' već postoji") {
                menus.upsertTaxRate(restaurantId, id, name, percent, isDefault)
            }
        }

    // ---- prices: their own permission, because who may change one is a different question ----

    fun upsertPriceList(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID?,
        list: PriceList,
    ): PriceList =
        editing(caller, MANAGE_PRICES, restaurantId) {
            list.validate()
            val saved =
                ConstraintViolations.translating("price_list_restaurant_id_name_key", "Cenovnik '${list.name}' već postoji") {
                    menus.upsertPriceList(restaurantId, id, list)
                }
            list.copy(id = saved)
        }

    fun setPrice(
        caller: AccessToken,
        restaurantId: UUID,
        itemId: UUID,
        priceListId: UUID,
        amount: BigDecimal,
        from: Instant?,
    ) = editing(caller, MANAGE_PRICES, restaurantId) {
        val now = Instant.now(clock)
        requireField(amount.signum() >= 0 && amount <= HIGHEST_PRICE, "amount", "Cena mora biti od 0 do ${HIGHEST_PRICE.toPlainString()}")
        requireField(from == null || from.isAfter(now.minus(CLOCK_SKEW)), "validFrom", "Cena se ne može menjati unazad")
        menus.setPrice(restaurantId, itemId, priceListId, amount, maxOf(from ?: now, now))
    }

    fun prices(
        caller: AccessToken,
        restaurantId: UUID,
        priceListId: UUID,
    ): List<ItemPriceRow> {
        permissions.require(caller, MANAGE_PRICES, restaurantId)
        return menus.prices(restaurantId, priceListId, Instant.now(clock))
    }

    /** Every change is one transaction with the new revision, or a reader could keep the old menu. */
    private fun <T : Any> editing(
        caller: AccessToken,
        permission: String,
        restaurantId: UUID,
        change: () -> T,
    ): T {
        permissions.require(caller, permission, restaurantId)
        return transactions.execute {
            menus.bumpRevision(restaurantId)
            change()
        }
    }

    private companion object {
        const val ACTIVE = "ACTIVE"
        const val MANAGE_MENU = "menu:manage"
        const val MANAGE_PRICES = "price:manage"
        const val MAX_NAME = 80
        val MENU_STATUSES = setOf("DRAFT", ACTIVE, "ARCHIVED")
        val HUNDRED = BigDecimal("100")
        val HIGHEST_PRICE = BigDecimal("9999999.99")
        val CLOCK_SKEW: Duration = Duration.ofMinutes(1)
    }
}
