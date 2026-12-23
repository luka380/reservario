package com.reservario.ordering.api

import com.google.protobuf.Timestamp
import com.reservario.ordering.api.OrderingProtos.toLocalDateOrNull
import com.reservario.ordering.api.OrderingProtos.toUuidOrNull
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.MenuView
import com.reservario.ordering.infrastructure.ModifierGroupView
import com.reservario.ordering.infrastructure.ReceiptRow
import com.reservario.ordering.infrastructure.Session
import com.reservario.platform.grpc.WireValues
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import com.reservario.contracts.common.v1.BusinessDate as ProtoDate
import com.reservario.contracts.common.v1.Money as ProtoMoney
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.ordering.v1.Bill as ProtoBill
import com.reservario.contracts.ordering.v1.BillLine as ProtoBillLine
import com.reservario.contracts.ordering.v1.Menu as ProtoMenu
import com.reservario.contracts.ordering.v1.MenuItem as ProtoMenuItem
import com.reservario.contracts.ordering.v1.MenuSection as ProtoMenuSection
import com.reservario.contracts.ordering.v1.ModifierGroup as ProtoModifierGroup
import com.reservario.contracts.ordering.v1.ModifierOption as ProtoModifierOption
import com.reservario.contracts.ordering.v1.Order as ProtoOrder
import com.reservario.contracts.ordering.v1.OrderLine as ProtoOrderLine
import com.reservario.contracts.ordering.v1.OrderLineModifier as ProtoModifier
import com.reservario.contracts.ordering.v1.Payment as ProtoPayment
import com.reservario.contracts.ordering.v1.Receipt as ProtoReceipt
import com.reservario.contracts.ordering.v1.TableSession as ProtoSession

/** Domain types to wire types, in one place. */
object OrderingProtos {
    fun uuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

    fun ProtoDate.toLocalDateOrNull(): LocalDate? = WireValues.dateOrNull(year, month, day)

    fun money(value: BigDecimal): ProtoMoney =
        ProtoMoney
            .newBuilder()
            .setAmountMinor(Money.toMinor(value))
            .setCurrency("RSD")
            .build()

    fun ProtoMoney.toDecimal(): BigDecimal = Money.ofMinor(amountMinor)

    fun timestamp(value: Instant): Timestamp =
        Timestamp
            .newBuilder()
            .setSeconds(value.epochSecond)
            .setNanos(value.nano)
            .build()

    fun session(session: Session): ProtoSession =
        ProtoSession
            .newBuilder()
            .setId(uuid(session.id))
            .setRestaurantId(uuid(session.restaurantId))
            .apply { session.reservationId?.let { setReservationId(uuid(it)) } }
            .addAllTableUnitIds(session.tables.map { uuid(it.unitId) })
            .addAllTableLabels(session.tables.map { it.label })
            .setGuestCount(session.guestCount)
            .setStatus(session.status)
            .setOpenedAt(timestamp(session.openedAt))
            .apply { session.closedAt?.let { setClosedAt(timestamp(it)) } }
            .addAllOrders(
                session.orders.map { order ->
                    ProtoOrder
                        .newBuilder()
                        .setId(uuid(order.id))
                        .setOrderNo(order.orderNo)
                        .setServerName(order.serverName)
                        .setStatus(order.status)
                        .addAllLines(order.lines.map(::orderLine))
                        .build()
                },
            ).setRunningTotal(
                money(
                    session
                        .allLines()
                        .fold(Money.ZERO) { running, line -> running.add(line.gross()) },
                ),
            ).setVersion(session.version)
            .build()

    fun orderLine(line: OrderLine): ProtoOrderLine =
        ProtoOrderLine
            .newBuilder()
            .setId(uuid(line.id))
            .apply { line.menuItemId?.let { setMenuItemId(uuid(it)) } }
            .setItemName(line.itemName)
            .setUnitPrice(money(line.unitPrice))
            .setTaxPercent(line.taxPercent.toPlainString())
            .setQuantity(line.quantity.toPlainString())
            .setCourseNo(line.courseNo)
            .setStatus(line.status.name)
            .setNote(line.note.orEmpty())
            .setVoidReason(line.voidReason.orEmpty())
            .addAllModifiers(
                line.modifiers.map { modifier ->
                    val builder = ProtoModifier.newBuilder().setName(modifier.name).setPriceDelta(money(modifier.priceDelta))
                    modifier.optionId?.let { builder.setOptionId(uuid(it)) }
                    builder.build()
                },
            ).setLineTotal(money(line.gross()))
            .build()

    fun bill(
        row: BillRow,
        lineNames: Map<UUID, String>,
        lineTotals: Map<UUID, BigDecimal>,
    ): ProtoBill =
        ProtoBill
            .newBuilder()
            .setId(uuid(row.id))
            .setSessionId(uuid(row.sessionId))
            .setBillNo(row.billNo)
            .setStatus(row.status)
            .setSubtotal(money(row.totals.subtotal))
            .setDiscountTotal(money(row.totals.discountTotal))
            .setTaxTotal(money(row.totals.taxTotal))
            .setServiceCharge(money(row.totals.serviceCharge))
            .setTotal(money(row.totals.total))
            .setPaid(money(row.paid()))
            .addAllLines(
                row.lines.map {
                    ProtoBillLine
                        .newBuilder()
                        .setOrderLineId(uuid(it.orderLineId))
                        .setItemName(lineNames[it.orderLineId].orEmpty())
                        .setQuantityShare(it.quantityShare.toPlainString())
                        .setLineTotal(money(lineTotals[it.orderLineId] ?: Money.ZERO))
                        .build()
                },
            ).addAllPayments(row.payments.map(::payment))
            .build()

    private fun payment(row: com.reservario.ordering.infrastructure.PaymentRow): ProtoPayment {
        val builder =
            ProtoPayment
                .newBuilder()
                .setId(uuid(row.id))
                .setMethod(row.method)
                .setAmount(money(row.amount))
                .setReference(row.reference.orEmpty())
                .setCreatedAt(timestamp(row.createdAt))
        row.tendered?.let { builder.setTendered(money(it)) }
        row.changeGiven?.let { builder.setChangeGiven(money(it)) }
        return builder.build()
    }

    fun receipt(row: ReceiptRow): ProtoReceipt =
        ProtoReceipt
            .newBuilder()
            .setId(uuid(row.id))
            .setBillId(uuid(row.billId))
            .setReceiptNumber(row.number)
            .setIssuedAt(timestamp(row.issuedAt))
            .setReprintCount(row.reprintCount)
            .setDocumentJson(row.document)
            .build()

    private fun modifierGroup(group: ModifierGroupView): ProtoModifierGroup =
        ProtoModifierGroup
            .newBuilder()
            .setId(uuid(group.id))
            .setName(group.name)
            .setMinSelect(group.minSelect)
            .setMaxSelect(group.maxSelect)
            .addAllOptions(
                group.options.map { option ->
                    ProtoModifierOption
                        .newBuilder()
                        .setId(uuid(option.id))
                        .setName(option.name)
                        .setPriceDelta(money(option.priceDelta))
                        .build()
                },
            ).build()

    fun menu(view: MenuView): ProtoMenu =
        ProtoMenu
            .newBuilder()
            .setId(uuid(view.id))
            .setRestaurantId(uuid(view.restaurantId))
            .setName(view.name)
            .setStatus(view.status)
            .setPriceListName(view.priceListName.orEmpty())
            .addAllSections(
                view.sections.map { section ->
                    ProtoMenuSection
                        .newBuilder()
                        .setId(uuid(section.id))
                        .setName(section.name)
                        .setDisplayOrder(section.displayOrder)
                        .addAllItems(
                            section.items.map { item ->
                                ProtoMenuItem
                                    .newBuilder()
                                    .setId(uuid(item.id))
                                    .setSectionId(uuid(item.sectionId))
                                    .setSku(item.sku.orEmpty())
                                    .setName(item.name)
                                    .setDescription(item.description.orEmpty())
                                    .setPrice(money(item.price))
                                    .setTaxPercent(item.taxPercent.toPlainString())
                                    .addAllAllergens(item.allergens)
                                    .addAllTags(item.tags)
                                    .setPrepStation(item.prepStation.orEmpty())
                                    .setAvailable(item.available)
                                    .setDisplayOrder(item.displayOrder)
                                    .setStatus(item.status)
                                    // The choices a till has to offer beside the item. Without
                                    // them a required group is invisible until the order is
                                    // refused for not satisfying it.
                                    .addAllModifierGroups(item.modifierGroups.map(::modifierGroup))
                                    .build()
                            },
                        ).build()
                },
            ).build()
}
