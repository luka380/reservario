package com.reservario.ordering.domain

import com.reservario.platform.core.error.DomainError
import java.math.BigDecimal
import java.util.UUID

enum class LineStatus { ORDERED, FIRED, SERVED, VOID }

data class LineModifier(
    val optionId: UUID?,
    val name: String,
    val priceDelta: BigDecimal,
)

data class OrderLine(
    val id: UUID,
    val menuItemId: UUID?,
    val itemName: String,
    val unitPrice: BigDecimal,
    val taxPercent: BigDecimal,
    val quantity: BigDecimal,
    val courseNo: Int = 1,
    val status: LineStatus = LineStatus.ORDERED,
    val note: String? = null,
    val voidReason: String? = null,
    val modifiers: List<LineModifier> = emptyList(),
) {
    /** What one of this item costs, including whatever was added to it. */
    fun unitWithModifiers(): BigDecimal = modifiers.fold(unitPrice) { running, modifier -> running.add(modifier.priceDelta) }

    /** The line as charged. A voided line contributes nothing but is never removed. */
    fun gross(share: BigDecimal = quantity): BigDecimal =
        if (status == LineStatus.VOID) Money.ZERO else Money.round(unitWithModifiers().multiply(share))
}

enum class DiscountKind { PERCENT, AMOUNT }

data class Discount(
    val kind: DiscountKind,
    val value: BigDecimal,
    val reason: String,
    val orderLineId: UUID? = null,
)

data class BillTotals(
    val subtotal: BigDecimal,
    val discountTotal: BigDecimal,
    val taxTotal: BigDecimal,
    val serviceCharge: BigDecimal,
    val total: BigDecimal,
)

/**
 * Works out what a table owes.
 *
 * Menu prices include PDV, so tax is extracted from the total rather than added to it, and a
 * discount reduces the gross — which means the tax has to be recomputed on what is actually
 * charged, not scaled from the tax on the original. Scaling would be close, and wrong.
 */
object BillCalculator {
    fun totals(
        lines: List<Pair<OrderLine, BigDecimal>>,
        discounts: List<Discount> = emptyList(),
        serviceChargePercent: BigDecimal = BigDecimal.ZERO,
    ): BillTotals {
        val chargeable = lines.filter { (line, _) -> line.status != LineStatus.VOID }
        val lineGross = chargeable.map { (line, share) -> line.gross(share) }
        val gross = lineGross.fold(BigDecimal.ZERO, BigDecimal::add)

        val lineDiscounts = perLineDiscounts(chargeable, discounts)
        val billDiscount = billLevelDiscount(gross.subtract(lineDiscounts.fold(BigDecimal.ZERO, BigDecimal::add)), discounts)
        val discountTotal = lineDiscounts.fold(billDiscount, BigDecimal::add)

        // The bill-level part is spread over the lines so each line's tax is computed on what
        // that line actually contributed after the discount.
        val afterLineDiscounts =
            chargeable.indices.map { lineGross[it].subtract(lineDiscounts[it]).max(Money.ZERO) }
        val spread = Money.apportion(billDiscount, afterLineDiscounts)

        val taxTotal =
            chargeable.indices
                .map { index ->
                    val taxable = afterLineDiscounts[index].subtract(spread[index]).max(Money.ZERO)
                    Money.taxWithin(taxable, chargeable[index].first.taxPercent)
                }.fold(BigDecimal.ZERO, BigDecimal::add)

        val chargedBeforeService = gross.subtract(discountTotal).max(Money.ZERO)
        val serviceCharge = Money.percentOf(chargedBeforeService, serviceChargePercent)

        return BillTotals(
            // Net of what is actually charged, not of the pre-discount gross: a receipt's
            // osnovica must add up with its PDV to the amount the guest hands over.
            subtotal = Money.round(chargedBeforeService.subtract(taxTotal)),
            discountTotal = Money.round(discountTotal),
            taxTotal = Money.round(taxTotal),
            serviceCharge = serviceCharge,
            total = Money.round(chargedBeforeService.add(serviceCharge)),
        )
    }

    private fun perLineDiscounts(
        lines: List<Pair<OrderLine, BigDecimal>>,
        discounts: List<Discount>,
    ): List<BigDecimal> =
        lines.map { (line, share) ->
            discounts
                .filter { it.orderLineId == line.id }
                .fold(Money.ZERO) { running, discount ->
                    running.add(amountOf(discount, line.gross(share)))
                }.min(line.gross(share))
        }

    private fun billLevelDiscount(
        base: BigDecimal,
        discounts: List<Discount>,
    ): BigDecimal =
        discounts
            .filter { it.orderLineId == null }
            .fold(Money.ZERO) { running, discount -> running.add(amountOf(discount, base)) }
            .min(base.max(Money.ZERO))

    private fun amountOf(
        discount: Discount,
        base: BigDecimal,
    ): BigDecimal =
        when (discount.kind) {
            DiscountKind.PERCENT -> {
                if (discount.value > BigDecimal("100")) {
                    throw DomainError.Invalid("value", "Popust ne može biti veći od 100%")
                }
                Money.percentOf(base, discount.value)
            }
            DiscountKind.AMOUNT -> Money.round(discount.value)
        }
}
