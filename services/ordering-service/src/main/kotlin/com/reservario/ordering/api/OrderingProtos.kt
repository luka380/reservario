package com.reservario.ordering.api

import com.google.protobuf.Timestamp
import com.reservario.ordering.api.OrderingProtos.toLocalDateOrNull
import com.reservario.ordering.api.OrderingProtos.toUuidOrNull
import com.reservario.ordering.application.Takings
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.domain.PriceList
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.MenuHeader
import com.reservario.ordering.infrastructure.MenuView
import com.reservario.ordering.infrastructure.ModifierGroupView
import com.reservario.ordering.infrastructure.PaymentRow
import com.reservario.ordering.infrastructure.ReceiptRow
import com.reservario.ordering.infrastructure.ReceiptSummary
import com.reservario.ordering.infrastructure.Session
import com.reservario.ordering.infrastructure.TaxRateRow
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.WireValues
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import com.reservario.contracts.common.v1.BusinessDate as ProtoDate
import com.reservario.contracts.common.v1.Money as ProtoMoney
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.ordering.v1.Bill as ProtoBill
import com.reservario.contracts.ordering.v1.BillDiscount as ProtoDiscount
import com.reservario.contracts.ordering.v1.BillLine as ProtoBillLine
import com.reservario.contracts.ordering.v1.DayTakings as ProtoDayTakings
import com.reservario.contracts.ordering.v1.ItemSales as ProtoItemSales
import com.reservario.contracts.ordering.v1.Menu as ProtoMenu
import com.reservario.contracts.ordering.v1.MenuItem as ProtoMenuItem
import com.reservario.contracts.ordering.v1.MenuSection as ProtoMenuSection
import com.reservario.contracts.ordering.v1.MethodTakings as ProtoMethodTakings
import com.reservario.contracts.ordering.v1.ModifierGroup as ProtoModifierGroup
import com.reservario.contracts.ordering.v1.ModifierOption as ProtoModifierOption
import com.reservario.contracts.ordering.v1.Order as ProtoOrder
import com.reservario.contracts.ordering.v1.OrderLine as ProtoOrderLine
import com.reservario.contracts.ordering.v1.OrderLineModifier as ProtoModifier
import com.reservario.contracts.ordering.v1.Payment as ProtoPayment
import com.reservario.contracts.ordering.v1.PriceList as ProtoPriceList
import com.reservario.contracts.ordering.v1.Receipt as ProtoReceipt
import com.reservario.contracts.ordering.v1.ReceiptSummary as ProtoReceiptSummary
import com.reservario.contracts.ordering.v1.TableSession as ProtoSession
import com.reservario.contracts.ordering.v1.Takings as ProtoTakings
import com.reservario.contracts.ordering.v1.TaxRate as ProtoTaxRate

/** Domain types to wire types, in one place. */
object OrderingProtos {
    fun uuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

    fun ProtoDate.toLocalDateOrNull(): LocalDate? = WireValues.dateOrNull(year, month, day)

    fun money(
        value: BigDecimal,
        currency: String,
    ): ProtoMoney =
        ProtoMoney
            .newBuilder()
            .setAmountMinor(Money.toMinor(value))
            .setCurrency(currency)
            .build()

    fun date(value: LocalDate): ProtoDate =
        ProtoDate
            .newBuilder()
            .setYear(value.year)
            .setMonth(value.monthValue)
            .setDay(value.dayOfMonth)
            .build()

    /** A number sent as text, so that nothing is lost in a float on the way. */
    fun decimal(
        raw: String,
        field: String,
    ): BigDecimal =
        raw.toBigDecimalOrNull()?.takeIf { it.precision() - it.scale() <= MAX_DIGITS && it.scale() <= MAX_DIGITS }
            ?: throw DomainError.Invalid(field, "Neispravan broj: '$raw'")

    private const val MAX_DIGITS = 12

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
                        .addAllLines(order.lines.map { orderLine(it, session.currency) })
                        .build()
                },
            ).setRunningTotal(
                money(
                    session
                        .allLines()
                        .fold(Money.ZERO) { running, line -> running.add(line.gross()) },
                    session.currency,
                ),
            ).setVersion(session.version)
            .setBillRequested(session.billRequested)
            .build()

    private fun orderLine(
        line: OrderLine,
        currency: String,
    ): ProtoOrderLine =
        ProtoOrderLine
            .newBuilder()
            .setId(uuid(line.id))
            .apply { line.menuItemId?.let { setMenuItemId(uuid(it)) } }
            .setItemName(line.itemName)
            .setUnitPrice(money(line.unitPrice, currency))
            .setTaxPercent(line.taxPercent.toPlainString())
            .setQuantity(line.quantity.toPlainString())
            .setCourseNo(line.courseNo)
            .setStatus(line.status.name)
            .setNote(line.note.orEmpty())
            .setVoidReason(line.voidReason.orEmpty())
            .addAllModifiers(
                line.modifiers.map { modifier ->
                    val builder = ProtoModifier.newBuilder().setName(modifier.name).setPriceDelta(money(modifier.priceDelta, currency))
                    modifier.optionId?.let { builder.setOptionId(uuid(it)) }
                    builder.build()
                },
            ).setLineTotal(money(line.gross(), currency))
            .build()

    fun bill(
        row: BillRow,
        session: Session,
    ): ProtoBill {
        val lines = session.allLines().associateBy { it.id }
        val currency = row.currency
        return ProtoBill
            .newBuilder()
            .setId(uuid(row.id))
            .setSessionId(uuid(row.sessionId))
            .setBillNo(row.billNo)
            .setStatus(row.status)
            .setSubtotal(money(row.totals.subtotal, currency))
            .setDiscountTotal(money(row.totals.discountTotal, currency))
            .setTaxTotal(money(row.totals.taxTotal, currency))
            .setServiceCharge(money(row.totals.serviceCharge, currency))
            .setTotal(money(row.totals.total, currency))
            .setPaid(money(row.paid(), currency))
            .setReceiptIssued(row.receiptIssued)
            // Every line carries its name and its share of the total, so a till can print them.
            .addAllLines(
                row.lines.mapNotNull { assignment ->
                    lines[assignment.orderLineId]?.let { line ->
                        ProtoBillLine
                            .newBuilder()
                            .setOrderLineId(uuid(line.id))
                            .setItemName(line.itemName)
                            .setQuantityShare(assignment.quantityShare.toPlainString())
                            .setLineTotal(money(assignment.gross ?: Money.ZERO, currency))
                            .build()
                    }
                },
            ).addAllPayments(row.payments.map { payment(it, currency) })
            .addAllDiscounts(row.discounts.map(::discount))
            .build()
    }

    fun receiptSummary(row: ReceiptSummary): ProtoReceiptSummary =
        ProtoReceiptSummary
            .newBuilder()
            .setBillId(uuid(row.billId))
            .setSessionId(uuid(row.sessionId))
            .setReceiptNumber(row.number)
            .setIssuedAt(timestamp(row.issuedAt))
            .addAllTableLabels(row.tables)
            .setTotal(money(row.total, row.currency))
            .setRefunded(money(row.refunded, row.currency))
            .build()

    private fun discount(row: Discount): ProtoDiscount =
        ProtoDiscount
            .newBuilder()
            .setId(uuid(row.id))
            .apply { row.orderLineId?.let { setOrderLineId(uuid(it)) } }
            .setKind(row.kind.name)
            .setValue(row.value.toPlainString())
            .setReason(row.reason)
            .build()

    private fun payment(
        row: PaymentRow,
        currency: String,
    ): ProtoPayment {
        val builder =
            ProtoPayment
                .newBuilder()
                .setId(uuid(row.id))
                .setMethod(row.method)
                .setAmount(money(row.amount, currency))
                .setReference(row.reference.orEmpty())
                .setCreatedAt(timestamp(row.createdAt))
                .setRefunded(money(row.refunded, currency))
        row.tendered?.let { builder.setTendered(money(it, currency)) }
        row.changeGiven?.let { builder.setChangeGiven(money(it, currency)) }
        return builder.build()
    }

    fun takings(takings: Takings): ProtoTakings =
        ProtoTakings
            .newBuilder()
            .addAllDays(
                takings.days.map {
                    ProtoDayTakings
                        .newBuilder()
                        .setDate(date(it.date))
                        .setSessions(it.sessions)
                        .setGuests(it.guests)
                        .setRevenue(money(it.revenue, takings.currency))
                        .build()
                },
            ).addAllMethods(
                takings.methods.map {
                    ProtoMethodTakings
                        .newBuilder()
                        .setMethod(it.method)
                        .setAmount(money(it.amount, takings.currency))
                        .build()
                },
            ).addAllBestSellers(
                takings.bestSellers.map {
                    ProtoItemSales
                        .newBuilder()
                        .setItemName(it.itemName)
                        .setQuantity(it.quantity.stripTrailingZeros().toPlainString())
                        .setAmount(money(it.amount, takings.currency))
                        .build()
                },
            ).build()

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

    fun priceList(list: PriceList): ProtoPriceList =
        ProtoPriceList
            .newBuilder()
            .setId(uuid(list.id))
            .setName(list.name)
            .setPriority(list.priority)
            .setStatus(list.status)
            .setWeekdayMask(list.weekdayMask ?: 0)
            .setStartsAt(list.startsAt?.toString().orEmpty())
            .setEndsAt(list.endsAt?.toString().orEmpty())
            .apply {
                list.activeFrom?.let { setActiveFrom(date(it)) }
                list.activeTo?.let { setActiveTo(date(it)) }
            }.build()

    fun taxRate(rate: TaxRateRow): ProtoTaxRate =
        ProtoTaxRate
            .newBuilder()
            .setId(uuid(rate.id))
            .setName(rate.name)
            .setPercent(rate.percent.toPlainString())
            .setIsDefault(rate.isDefault)
            .build()

    /** A menu by name alone, for choosing between them. */
    fun menu(
        restaurantId: UUID,
        header: MenuHeader,
    ): ProtoMenu =
        ProtoMenu
            .newBuilder()
            .setId(uuid(header.id))
            .setRestaurantId(uuid(restaurantId))
            .setName(header.name)
            .setStatus(header.status)
            .build()

    fun modifierGroup(
        group: ModifierGroupView,
        currency: String,
    ): ProtoModifierGroup =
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
                        .setPriceDelta(money(option.priceDelta, currency))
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
                                    .apply { item.price?.let { setPrice(money(it, view.currency)) } }
                                    .apply { item.taxRateId?.let { setTaxRateId(uuid(it)) } }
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
                                    .addAllModifierGroups(item.modifierGroups.map { modifierGroup(it, view.currency) })
                                    .build()
                            },
                        ).build()
                },
            ).build()
}
