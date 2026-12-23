package com.reservario.ordering.api

import com.google.protobuf.Empty
import com.reservario.contracts.ordering.v1.GetMenuRequest
import com.reservario.contracts.ordering.v1.GetMenuSetupRequest
import com.reservario.contracts.ordering.v1.ItemPrice
import com.reservario.contracts.ordering.v1.ListPricesRequest
import com.reservario.contracts.ordering.v1.ListPricesResponse
import com.reservario.contracts.ordering.v1.MenuServiceGrpcKt
import com.reservario.contracts.ordering.v1.RetireItemRequest
import com.reservario.contracts.ordering.v1.RetireModifierGroupRequest
import com.reservario.contracts.ordering.v1.RetireSectionRequest
import com.reservario.contracts.ordering.v1.SetItemAvailabilityRequest
import com.reservario.contracts.ordering.v1.SetPriceRequest
import com.reservario.contracts.ordering.v1.UpsertItemRequest
import com.reservario.contracts.ordering.v1.UpsertMenuRequest
import com.reservario.contracts.ordering.v1.UpsertModifierGroupRequest
import com.reservario.contracts.ordering.v1.UpsertPriceListRequest
import com.reservario.contracts.ordering.v1.UpsertSectionRequest
import com.reservario.contracts.ordering.v1.UpsertTaxRateRequest
import com.reservario.ordering.api.OrderingProtos.toDecimal
import com.reservario.ordering.api.OrderingProtos.toLocalDateOrNull
import com.reservario.ordering.api.OrderingProtos.toUuidOrNull
import com.reservario.ordering.application.MenuAppService
import com.reservario.ordering.domain.MenuItemSpec
import com.reservario.ordering.domain.ModifierGroupSpec
import com.reservario.ordering.domain.ModifierOptionSpec
import com.reservario.ordering.domain.PriceList
import com.reservario.ordering.infrastructure.TaxRateRow
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalTime
import java.util.UUID
import com.reservario.contracts.ordering.v1.Menu as ProtoMenu
import com.reservario.contracts.ordering.v1.MenuItem as ProtoMenuItem
import com.reservario.contracts.ordering.v1.MenuSection as ProtoMenuSection
import com.reservario.contracts.ordering.v1.MenuSetup as ProtoMenuSetup
import com.reservario.contracts.ordering.v1.ModifierGroup as ProtoModifierGroup
import com.reservario.contracts.ordering.v1.PriceList as ProtoPriceList
import com.reservario.contracts.ordering.v1.TaxRate as ProtoTaxRate

@Component
class MenuGrpcService(
    private val menus: MenuAppService,
    private val caller: CallerResolver,
) : MenuServiceGrpcKt.MenuServiceCoroutineImplBase() {
    override suspend fun getMenu(request: GetMenuRequest): ProtoMenu =
        mapDomainErrors {
            OrderingProtos.menu(
                menus.view(
                    caller = caller.orNull(),
                    restaurantId = requireId(request.restaurantId.toUuidOrNull()),
                    menuId = request.menuId.toUuidOrNull(),
                    at = if (request.hasAt()) Instant.ofEpochSecond(request.at.seconds) else null,
                    everything = request.includeUnavailable,
                ),
            )
        }

    override suspend fun getMenuSetup(request: GetMenuSetupRequest): ProtoMenuSetup =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val setup = menus.setup(caller.require(), restaurantId)
            ProtoMenuSetup
                .newBuilder()
                .addAllMenus(setup.menus.map { OrderingProtos.menu(restaurantId, it) })
                .addAllPriceLists(setup.priceLists.map(OrderingProtos::priceList))
                .addAllTaxRates(setup.taxRates.map(OrderingProtos::taxRate))
                .addAllModifierGroups(setup.modifierGroups.map { OrderingProtos.modifierGroup(it, setup.currency) })
                .build()
        }

    override suspend fun upsertMenu(request: UpsertMenuRequest): ProtoMenu =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val saved =
                menus.upsertMenu(
                    caller.require(),
                    restaurantId,
                    request.id.toUuidOrNull(),
                    request.name.trim(),
                    request.status.ifBlank { "ACTIVE" },
                )
            OrderingProtos.menu(restaurantId, saved)
        }

    override suspend fun upsertSection(request: UpsertSectionRequest): ProtoMenuSection =
        mapDomainErrors {
            val name = request.name.trim()
            val id =
                menus.upsertSection(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    requireId(request.menuId.toUuidOrNull()),
                    request.id.toUuidOrNull(),
                    name,
                    request.displayOrder,
                )
            ProtoMenuSection
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setName(name)
                .setDisplayOrder(request.displayOrder)
                .build()
        }

    override suspend fun retireSection(request: RetireSectionRequest): Empty =
        mapDomainErrors {
            menus.retireSection(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                requireId(request.sectionId.toUuidOrNull()),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun upsertItem(request: UpsertItemRequest): ProtoMenuItem =
        mapDomainErrors {
            val item =
                MenuItemSpec(
                    id = request.id.toUuidOrNull(),
                    sectionId = requireId(request.sectionId.toUuidOrNull()),
                    sku = request.sku.trim().ifBlank { null },
                    name = request.name.trim(),
                    description = request.description.trim().ifBlank { null },
                    taxRateId = request.taxRateId.toUuidOrNull(),
                    allergens = request.allergensList.toList(),
                    tags = request.tagsList.toList(),
                    prepStation = request.prepStation.ifBlank { null },
                    displayOrder = request.displayOrder,
                    modifierGroupIds = request.modifierGroupIdsList.mapNotNull { it.toUuidOrNull() },
                )
            val id = menus.upsertItem(caller.require(), requireId(request.restaurantId.toUuidOrNull()), item)
            ProtoMenuItem
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setSectionId(request.sectionId)
                .setName(item.name)
                .setSku(item.sku.orEmpty())
                .build()
        }

    override suspend fun setItemAvailability(request: SetItemAvailabilityRequest): ProtoMenuItem =
        mapDomainErrors {
            val itemId = requireId(request.itemId.toUuidOrNull())
            menus.setAvailability(caller.require(), requireId(request.restaurantId.toUuidOrNull()), itemId, request.available)
            ProtoMenuItem
                .newBuilder()
                .setId(OrderingProtos.uuid(itemId))
                .setAvailable(request.available)
                .build()
        }

    override suspend fun retireItem(request: RetireItemRequest): Empty =
        mapDomainErrors {
            menus.retireItem(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                requireId(request.itemId.toUuidOrNull()),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun upsertPriceList(request: UpsertPriceListRequest): ProtoPriceList =
        mapDomainErrors {
            val list =
                PriceList(
                    // Replaced by the row's own when it is saved.
                    id = NOT_SAVED,
                    name = request.name.trim(),
                    priority = request.priority,
                    activeFrom = request.activeFrom.toLocalDateOrNull(),
                    activeTo = request.activeTo.toLocalDateOrNull(),
                    weekdayMask = request.weekdayMask.takeIf { it != 0 && it != EVERY_DAY },
                    startsAt = timeOrNull(request.startsAt, "startsAt"),
                    endsAt = timeOrNull(request.endsAt, "endsAt"),
                    status = request.status.ifBlank { PriceList.ACTIVE },
                )
            OrderingProtos.priceList(
                menus.upsertPriceList(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    request.id.toUuidOrNull(),
                    list,
                ),
            )
        }

    override suspend fun setPrice(request: SetPriceRequest): Empty =
        mapDomainErrors {
            menus.setPrice(
                caller = caller.require(),
                restaurantId = requireId(request.restaurantId.toUuidOrNull()),
                itemId = requireId(request.menuItemId.toUuidOrNull()),
                priceListId = requireId(request.priceListId.toUuidOrNull()),
                amount = request.amount.toDecimal(),
                from = if (request.hasValidFrom()) Instant.ofEpochSecond(request.validFrom.seconds) else null,
            )
            Empty.getDefaultInstance()
        }

    override suspend fun listPrices(request: ListPricesRequest): ListPricesResponse =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val prices = menus.prices(caller.require(), restaurantId, requireId(request.priceListId.toUuidOrNull()))
            ListPricesResponse
                .newBuilder()
                .addAllPrices(
                    prices.map {
                        ItemPrice
                            .newBuilder()
                            .setMenuItemId(OrderingProtos.uuid(it.itemId))
                            .setAmount(OrderingProtos.money(it.amount, it.currency))
                            .setValidFrom(OrderingProtos.timestamp(it.validFrom))
                            .build()
                    },
                ).build()
        }

    override suspend fun upsertModifierGroup(request: UpsertModifierGroupRequest): ProtoModifierGroup =
        mapDomainErrors {
            val group =
                ModifierGroupSpec(
                    id = request.id.toUuidOrNull(),
                    name = request.name.trim(),
                    minSelect = request.minSelect,
                    maxSelect = request.maxSelect,
                    options =
                        request.optionsList.map {
                            ModifierOptionSpec(it.id.toUuidOrNull(), it.name.trim(), it.priceDelta.toDecimal())
                        },
                )
            val id = menus.upsertModifierGroup(caller.require(), requireId(request.restaurantId.toUuidOrNull()), group)
            ProtoModifierGroup
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setName(group.name)
                .setMinSelect(group.minSelect)
                .setMaxSelect(group.maxSelect)
                .build()
        }

    override suspend fun retireModifierGroup(request: RetireModifierGroupRequest): Empty =
        mapDomainErrors {
            menus.retireModifierGroup(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                requireId(request.id.toUuidOrNull()),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun upsertTaxRate(request: UpsertTaxRateRequest): ProtoTaxRate =
        mapDomainErrors {
            val name = request.name.trim()
            val percent = OrderingProtos.decimal(request.percent, "percent")
            val id =
                menus.upsertTaxRate(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    request.id.toUuidOrNull(),
                    name,
                    percent,
                    request.isDefault,
                )
            OrderingProtos.taxRate(TaxRateRow(id, name, percent, request.isDefault))
        }

    private fun timeOrNull(
        raw: String,
        field: String,
    ): LocalTime? =
        raw.ifBlank { null }?.let {
            runCatching { LocalTime.parse(it) }
                .getOrElse { throw DomainError.Invalid(field, "Vreme mora biti u obliku HH:mm") }
        }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        val NOT_SAVED: UUID = UUID(0, 0)

        /** All seven days ticked is the same as none in particular. */
        const val EVERY_DAY = 127
    }
}
