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
    /** Whoever answers for it, which is not whoever later divided the bill. */
    val authorizedBy: UUID? = null,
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

/** The part of a line that a bill already has its price for, which is not worked out again. */
data class ChargedShare(
    val orderLineId: UUID,
    val quantity: BigDecimal,
    val gross: BigDecimal,
    val discount: BigDecimal,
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
        charged: List<ChargedShare> = emptyList(),
    ): Map<UUID, List<BilledLine>> {
        val byLine = shares.groupBy { it.orderLineId }
        val chargedByLine = charged.groupBy { it.orderLineId }
        val soFar = mutableMapOf<UUID, BigDecimal>()
        return lines
            .filter { it.status != LineStatus.VOID }
            .flatMap { line ->
                val onLine = byLine[line.id].orEmpty().sortedBy { it.billId }
                val left = Left.of(line, discounts.filter { it.orderLineId == line.id }, chargedByLine[line.id].orEmpty())
                divide(left, onLine, soFar)
            }.groupBy({ it.first }, { it.second })
    }

    /** What there is of a line to divide, once those who have their price are out of it. */
    private data class Left(
        val line: OrderLine,
        val quantity: BigDecimal,
        val gross: BigDecimal,
        val discount: BigDecimal,
    ) {
        companion object {
            fun of(
                line: OrderLine,
                discounts: List<Discount>,
                charged: List<ChargedShare>,
            ): Left {
                val gross = line.gross()
                val discount = discounts.fold(Money.ZERO) { sum, next -> sum.add(BillCalculator.amountOf(next, gross)) }.min(gross)
                return Left(
                    line = line,
                    quantity = charged.fold(line.quantity) { left, share -> left.subtract(share.quantity) },
                    gross = charged.fold(gross) { left, share -> left.subtract(share.gross) }.max(Money.ZERO),
                    discount = charged.fold(discount) { left, share -> left.subtract(share.discount) }.max(Money.ZERO),
                )
            }
        }
    }

    private fun divide(
        left: Left,
        shares: List<BillShare>,
        soFar: MutableMap<UUID, BigDecimal>,
    ): List<Pair<UUID, BilledLine>> {
        if (shares.isEmpty()) return emptyList()
        // What no bill has claimed yet keeps its own part, or the others would be charged for it.
        val unclaimed = shares.fold(left.quantity) { rest, share -> rest.subtract(share.quantity) }.max(BigDecimal.ZERO)
        val weights = evened(shares.map { it.quantity }, SMALLEST_QUANTITY) + unclaimed

        fun owed(index: Int) = shares.getOrNull(index)?.let { soFar[it.billId] } ?: Money.ZERO
        val grosses = Money.apportion(left.gross, weights, weights.indices.map(::owed))
        // What is taken off starts with whoever would pay the most.
        val reductions = Money.apportion(left.discount, weights, weights.indices.map { owed(it).add(grosses[it]).negate() })
        return shares.mapIndexed { index, share ->
            soFar[share.billId] = owed(index).add(grosses[index]).subtract(reductions[index])
            share.billId to BilledLine(left.line, share.quantity, grosses[index], reductions[index])
        }
    }

    private val SMALLEST_QUANTITY = BigDecimal("0.000001")
}

/**
 * Equal shares are stored as 0.333333 and 0.333334, or 33.33 and 33.34, and counting that
 * difference again is how two people who agreed to pay the same end up two cents apart.
 */
private fun evened(
    shares: List<BigDecimal>,
    within: BigDecimal,
): List<BigDecimal> {
    val largest = shares.maxOrNull() ?: return shares
    return shares.map { if (largest.subtract(it) <= within) largest else it }
}

/** What is on one bill, and what was taken off all of it. */
data class BillContents(
    val lines: List<BilledLine>,
    val discounts: List<Discount>,
) {
    fun afterLineDiscounts(): List<BigDecimal> = lines.map { it.gross.subtract(it.discount).max(Money.ZERO) }

    /** A bill can carry the same percentage twice, and then the second is a discount of its own. */
    internal fun percentages(): List<Percentage> =
        discounts
            .filter { it.kind == DiscountKind.PERCENT }
            .groupBy { it.value.stripTrailingZeros() }
            .flatMap { (value, same) -> same.indices.map { Percentage(value, it) } }

    internal data class Percentage(
        val value: BigDecimal,
        val nth: Int,
    )
}

/**
 * What was given to the table as a whole, read back from the bills it was divided into, or
 * null when nobody could say.
 *
 * Amounts add up to what was promised. A percentage was given to the table only if every bill
 * has it.
 */
fun discountsOfTheWhole(bills: List<List<Discount>>): List<Discount>? {
    if (bills.size < 2) return bills.flatten()
    val (percentages, amounts) = bills.flatten().partition { it.kind == DiscountKind.PERCENT }
    val promised =
        amounts.groupBy { it.authorizedBy to it.reason }.values.map { parts ->
            parts.first().copy(id = Uuid7.generate(), value = parts.sumOf { it.value })
        }
    val shared =
        percentages.groupBy { Triple(it.value.stripTrailingZeros(), it.reason, it.authorizedBy) }.values.map { same ->
            val onEach = bills.map { bill -> bill.count { it in same } }.distinct()
            if (onEach.size > 1) return null
            same.take(onEach.single())
        }
    return promised + shared.flatten()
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
    ): BillTotals = totals(listOf(BillContents(lines, discounts)), serviceChargePercent).single()

    /**
     * The bills of one table, worked out together.
     *
     * Ten percent of each third is not a third of ten percent once both are rounded. So a
     * percentage the bills share is taken from what they come to together, and then divided.
     */
    fun totals(
        bills: List<BillContents>,
        serviceChargePercent: BigDecimal,
    ): List<BillTotals> {
        val bases = bills.map { it.afterLineDiscounts().fold(Money.ZERO, BigDecimal::add) }
        val reductions = reductions(bills, bases)
        val services = services(bases.zip(reductions, BigDecimal::subtract), serviceChargePercent)
        return bills.indices.map { totalsOf(bills[it], reductions[it], services[it]) }
    }

    private fun reductions(
        bills: List<BillContents>,
        bases: List<BigDecimal>,
    ): List<BigDecimal> {
        val taken =
            bills.map { bill -> bill.discounts.filter { it.kind == DiscountKind.AMOUNT }.sumOf { Money.round(it.value) } }.toMutableList()
        val percentages = bills.map { it.percentages() }
        percentages.flatten().distinct().forEach { percentage ->
            val sharing = bills.indices.filter { percentage in percentages[it] }
            val whole = Money.percentOf(sharing.sumOf { bases[it] }, percentage.value)
            // The odd cent off goes to whoever still owes the most.
            val parts = Money.apportion(whole, evened(sharing.map { bases[it] }, CENT), sharing.map { taken[it].subtract(bases[it]) })
            sharing.zip(parts).forEach { (bill, part) -> taken[bill] = taken[bill].add(part) }
        }
        return taken.zip(bases) { off, base -> off.min(base) }
    }

    private fun services(
        charged: List<BigDecimal>,
        percent: BigDecimal,
    ): List<BigDecimal> {
        if (percent.signum() == 0) return charged.map { Money.ZERO }
        val together = charged.fold(Money.ZERO, BigDecimal::add)
        val whole = together.add(Money.percentOf(together, percent))
        return Money.apportion(whole, evened(charged, CENT), charged.map { it.negate() }).zip(charged, BigDecimal::subtract)
    }

    private fun totalsOf(
        bill: BillContents,
        reduction: BigDecimal,
        serviceCharge: BigDecimal,
    ): BillTotals {
        val lines = bill.lines
        val afterLineDiscounts = bill.afterLineDiscounts()
        // The bill-level part is spread over the lines so each line's tax is computed on what
        // that line actually contributed after the discount.
        val spread = Money.apportion(reduction, afterLineDiscounts)
        val taxTotal =
            lines.indices.sumOf { index ->
                val taxable = afterLineDiscounts[index].subtract(spread[index]).max(Money.ZERO)
                Money.taxWithin(taxable, lines[index].line.taxPercent)
            }
        val charged = afterLineDiscounts.fold(Money.ZERO, BigDecimal::add).subtract(reduction)

        return BillTotals(
            // Net of what is actually charged, not of the pre-discount gross: a receipt's
            // osnovica must add up with its PDV to the amount the guest hands over.
            subtotal = Money.round(charged.subtract(taxTotal)),
            discountTotal = Money.round(lines.sumOf { it.gross }.subtract(charged)),
            taxTotal = Money.round(taxTotal),
            serviceCharge = serviceCharge,
            total = Money.round(charged.add(serviceCharge)),
        )
    }

    private val CENT = Money.ofMinor(1)

    internal fun amountOf(
        discount: Discount,
        base: BigDecimal,
    ): BigDecimal =
        when (discount.kind) {
            DiscountKind.PERCENT -> Money.percentOf(base, discount.value)
            DiscountKind.AMOUNT -> Money.round(discount.value)
        }
}
