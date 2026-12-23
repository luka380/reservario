package com.reservario.ordering.api

import com.google.protobuf.Empty
import com.reservario.contracts.ordering.v1.GetMenuRequest
import com.reservario.contracts.ordering.v1.MenuServiceGrpcKt
import com.reservario.contracts.ordering.v1.RetireItemRequest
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
import com.reservario.ordering.infrastructure.MenuAdminRepository
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.math.BigDecimal
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.ordering.v1.Menu as ProtoMenu
import com.reservario.contracts.ordering.v1.MenuItem as ProtoMenuItem
import com.reservario.contracts.ordering.v1.MenuSection as ProtoMenuSection
import com.reservario.contracts.ordering.v1.ModifierGroup as ProtoModifierGroup
import com.reservario.contracts.ordering.v1.PriceList as ProtoPriceList
import com.reservario.contracts.ordering.v1.TaxRate as ProtoTaxRate

@Component
class MenuGrpcService(
    private val menus: MenuAdminRepository,
    private val permissions: PermissionEvaluator,
    private val caller: CallerResolver,
    private val transactions: TransactionTemplate,
) : MenuServiceGrpcKt.MenuServiceCoroutineImplBase() {
    /** Public: a guest looking at a restaurant page should see the menu without signing in. */
    override suspend fun getMenu(request: GetMenuRequest): ProtoMenu =
        mapDomainErrors {
            val at = if (request.hasAt()) Instant.ofEpochSecond(request.at.seconds) else Instant.now()
            OrderingProtos.menu(
                menus.view(
                    restaurantId = requireId(request.restaurantId.toUuidOrNull()),
                    menuId = request.menuId.toUuidOrNull(),
                    at = at,
                    includeUnavailable = request.includeUnavailable,
                ),
            )
        }

    override suspend fun upsertMenu(request: UpsertMenuRequest): ProtoMenu =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            menus.upsertMenu(restaurantId, request.id.toUuidOrNull(), request.name, request.status.ifBlank { "ACTIVE" })
            OrderingProtos.menu(menus.view(restaurantId, null, Instant.now(), includeUnavailable = true))
        }

    override suspend fun upsertSection(request: UpsertSectionRequest): ProtoMenuSection =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            val id =
                menus.upsertSection(
                    restaurantId,
                    requireId(request.menuId.toUuidOrNull()),
                    request.id.toUuidOrNull(),
                    request.name,
                    request.displayOrder,
                )
            ProtoMenuSection
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setName(request.name)
                .setDisplayOrder(request.displayOrder)
                .build()
        }

    override suspend fun upsertItem(request: UpsertItemRequest): ProtoMenuItem =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            val id =
                menus.upsertItem(
                    restaurantId = restaurantId,
                    sectionId = requireId(request.sectionId.toUuidOrNull()),
                    id = request.id.toUuidOrNull(),
                    sku = request.sku.ifBlank { null },
                    name = request.name,
                    description = request.description.ifBlank { null },
                    taxRateId = request.taxRateId.toUuidOrNull(),
                    allergens = request.allergensList.toList(),
                    tags = request.tagsList.toList(),
                    prepStation = request.prepStation.ifBlank { null },
                    displayOrder = request.displayOrder,
                    modifierGroupIds = request.modifierGroupIdsList.mapNotNull { it.toUuidOrNull() },
                )
            ProtoMenuItem
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setSectionId(request.sectionId)
                .setName(request.name)
                .setSku(request.sku)
                .build()
        }

    override suspend fun setItemAvailability(request: SetItemAvailabilityRequest): ProtoMenuItem =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            val itemId = requireId(request.itemId.toUuidOrNull())
            menus.setAvailability(restaurantId, itemId, request.available)
            ProtoMenuItem
                .newBuilder()
                .setId(OrderingProtos.uuid(itemId))
                .setAvailable(request.available)
                .build()
        }

    override suspend fun retireItem(request: RetireItemRequest): Empty =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            menus.retireItem(restaurantId, requireId(request.itemId.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun upsertPriceList(request: UpsertPriceListRequest): ProtoPriceList =
        pricing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            val id =
                menus.upsertPriceList(
                    restaurantId,
                    request.id.toUuidOrNull(),
                    request.name,
                    request.priority,
                    request.activeFrom.toLocalDateOrNull(),
                    request.activeTo.toLocalDateOrNull(),
                )
            ProtoPriceList
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setName(request.name)
                .setPriority(request.priority)
                .setStatus("ACTIVE")
                .build()
        }

    override suspend fun setPrice(request: SetPriceRequest): Empty =
        pricing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            menus.setPrice(
                restaurantId = restaurantId,
                itemId = requireId(request.menuItemId.toUuidOrNull()),
                priceListId = requireId(request.priceListId.toUuidOrNull()),
                amount = request.amount.toDecimal(),
                from = if (request.hasValidFrom()) Instant.ofEpochSecond(request.validFrom.seconds) else Instant.now(),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun upsertModifierGroup(request: UpsertModifierGroupRequest): ProtoModifierGroup =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            val id =
                menus.upsertModifierGroup(
                    restaurantId = restaurantId,
                    id = request.id.toUuidOrNull(),
                    name = request.name,
                    minSelect = request.minSelect,
                    maxSelect = request.maxSelect,
                    options =
                        request.optionsList.map {
                            Triple(it.id.toUuidOrNull(), it.name, it.priceDelta.toDecimal())
                        },
                )
            ProtoModifierGroup
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setName(request.name)
                .setMinSelect(request.minSelect)
                .setMaxSelect(request.maxSelect)
                .build()
        }

    override suspend fun upsertTaxRate(request: UpsertTaxRateRequest): ProtoTaxRate =
        managing(request.restaurantId.toUuidOrNull()) { restaurantId ->
            val id =
                menus.upsertTaxRate(
                    restaurantId,
                    request.id.toUuidOrNull(),
                    request.name,
                    decimal(request.percent, "percent"),
                    request.isDefault,
                )
            ProtoTaxRate
                .newBuilder()
                .setId(OrderingProtos.uuid(id))
                .setName(request.name)
                .setPercent(request.percent)
                .setIsDefault(request.isDefault)
                .build()
        }

    private suspend fun <T> managing(
        restaurantId: UUID?,
        block: (UUID) -> T,
    ): T = authorised(restaurantId, "menu:manage", block)

    /** Prices are their own permission: who may change a price is a different question. */
    private suspend fun <T> pricing(
        restaurantId: UUID?,
        block: (UUID) -> T,
    ): T = authorised(restaurantId, "price:manage", block)

    private suspend fun <T> authorised(
        restaurantId: UUID?,
        permission: String,
        block: (UUID) -> T,
    ): T =
        mapDomainErrors {
            val id = requireId(restaurantId)
            permissions.require(caller.require(), permission, id)
            transactions.execute { block(id) }!!
        }

    private fun decimal(
        raw: String,
        field: String,
    ): BigDecimal =
        runCatching { BigDecimal(raw) }
            .getOrElse { throw DomainError.Invalid(field, "Neispravan broj: '$raw'") }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")
}
