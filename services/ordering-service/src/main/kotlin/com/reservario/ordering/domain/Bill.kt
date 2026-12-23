package com.reservario.ordering.domain

import com.reservario.platform.core.id.Uuid7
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
    fun gross(): BigDecimal = if (status == LineStatus.VOID) Money.ZERO else Money.round(unitWithModifiers().multiply(quantity))
}

enum class DiscountKind { PERCENT, AMOUNT }

data class Discount(
    val kind: DiscountKind,
    val value: BigDecimal,
    val reason: String,
    val orderLineId: UUID? = null,
    val id: UUID = Uuid7.generate(),
) {
    fun validate() {
        requireField(reason.isNotBlank(), "reason", "Popust zahteva razlog")
        requireField(value.signum() > 0, "value", "Popust mora biti veći od nule")
        requireField(kind != DiscountKind.PERCENT || value <= HUNDRED, "value", "Popust ne može biti veći od 100%")
    }

    private companion object {
        val HUNDRED = BigDecimal("100")
    }
}

data class BillTotals(
    val subtotal: BigDecimal,
    val discountTotal: BigDecimal,
    val taxTotal: BigDecimal,
    val serviceCharge: BigDecimal,
    val total: BigDecimal,
)

/** How much of a line is on one bill, and what that comes to. */
data class BilledLine(
    val line: OrderLine,
    val share: BigDecimal,
    val gross: BigDecimal,
    /** What was taken off this line itself, before anything taken off the whole bill. */
    val discount: BigDecimal = Money.ZERO,
)

/** The part of a line a bill claims. */
data class BillShare(
    val billId: UUID,
    val orderLineId: UUID,
    val quantity: BigDecimal,
)

/**
 * Divides what each line costs between the bills it is on.
 *
 * The line is worked out once and then shared out, never worked out separately for every bill:
 * three people paying a third of 99.99 would otherwise be asked for a cent more or less than
 * the table owes. The cent that is left over goes to whichever bill is lowest so far, or
 * whoever holds the first bill would pay it for every dish.
 */
object BillAllocator {
    fun allocate(
        lines: List<OrderLine>,
        shares: List<BillShare>,
        discounts: List<Discount>,
    ): Map<UUID, List<BilledLine>> {
        val byLine = shares.groupBy { it.orderLineId }
        val soFar = mutableMapOf<UUID, BigDecimal>()
        return lines
            .filter { it.status != LineStatus.VOID }
            .flatMap { line ->
                val onLine = byLine[line.id].orEmpty().sortedBy { it.billId }
                divide(line, onLine, discounts.filter { it.orderLineId == line.id }, soFar)
            }.groupBy({ it.first }, { it.second })
    }

    private fun divide(
        line: OrderLine,
        shares: List<BillShare>,
        discounts: List<Discount>,
        soFar: MutableMap<UUID, BigDecimal>,
    ): List<Pair<UUID, BilledLine>> {
        if (shares.isEmpty()) return emptyList()
        val gross = line.gross()
        val discount = discounts.fold(Money.ZERO) { sum, next -> sum.add(BillCalculator.amountOf(next, gross)) }.min(gross)
        // What no bill has claimed yet keeps its own part, or the others would be charged for it.
        val unclaimed = shares.fold(line.quantity) { left, share -> left.subtract(share.quantity) }.max(BigDecimal.ZERO)
        val weights = evened(shares.map { it.quantity }) + unclaimed

        fun owed(index: Int) = shares.getOrNull(index)?.let { soFar[it.billId] } ?: Money.ZERO
        val grosses = Money.apportion(gross, weights, weights.indices.map(::owed))
        // What is taken off starts with whoever would pay the most.
        val reductions = Money.apportion(discount, weights, weights.indices.map { owed(it).add(grosses[it]).negate() })
        return shares.mapIndexed { index, share ->
            soFar[share.billId] = owed(index).add(grosses[index]).subtract(reductions[index])
            share.billId to BilledLine(line, share.quantity, grosses[index], reductions[index])
        }
    }

    /** A third is stored as 0.333333 or 0.333334, and on a dear enough dish that shows. */
    private fun evened(quantities: List<BigDecimal>): List<BigDecimal> {
        val largest = quantities.max()
        return quantities.map { if (largest.subtract(it) <= SMALLEST_QUANTITY) largest else it }
    }

    private val SMALLEST_QUANTITY = BigDecimal("0.000001")
}

/**
 * Works out what a bill owes.
 *
 * Menu prices include PDV, so tax is extracted from the total rather than added to it, and a
 * discount reduces the gross — which means the tax has to be recomputed on what is actually
 * charged, not scaled from the tax on the original. Scaling would be close, and wrong.
 */
object BillCalculator {
    /** [discounts] are those on the bill as a whole; what is off a single line is in the line. */
    fun totals(
        lines: List<BilledLine>,
        discounts: List<Discount> = emptyList(),
        serviceChargePercent: BigDecimal = BigDecimal.ZERO,
    ): BillTotals {
        val gross = lines.fold(BigDecimal.ZERO) { sum, line -> sum.add(line.gross) }
        val afterLineDiscounts = lines.map { it.gross.subtract(it.discount).max(Money.ZERO) }
        val base = afterLineDiscounts.fold(BigDecimal.ZERO, BigDecimal::add)
        val billDiscount = discounts.fold(Money.ZERO) { sum, discount -> sum.add(amountOf(discount, base)) }.min(base)
        val discountTotal = gross.subtract(base).add(billDiscount)

        // The bill-level part is spread over the lines so each line's tax is computed on what
        // that line actually contributed after the discount.
        val spread = Money.apportion(billDiscount, afterLineDiscounts)
        val taxTotal =
            lines.indices
                .map { index ->
                    val taxable = afterLineDiscounts[index].subtract(spread[index]).max(Money.ZERO)
                    Money.taxWithin(taxable, lines[index].line.taxPercent)
                }.fold(BigDecimal.ZERO, BigDecimal::add)

        val chargedBeforeService = base.subtract(billDiscount)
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

    internal fun amountOf(
        discount: Discount,
        base: BigDecimal,
    ): BigDecimal =
        when (discount.kind) {
            DiscountKind.PERCENT -> Money.percentOf(base, discount.value)
            DiscountKind.AMOUNT -> Money.round(discount.value)
        }
}
