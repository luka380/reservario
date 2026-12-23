package com.reservario.ordering.domain

import java.math.BigDecimal
import java.math.RoundingMode

/**
 * Money, to the minor unit, never as a float.
 *
 * Everything rounds half-up at two decimal places at the moment it becomes a figure somebody
 * is charged. Intermediate arithmetic keeps full precision, so a bill is not the sum of
 * several roundings.
 */
object Money {
    const val SCALE = 2
    const val DEFAULT_CURRENCY = "RSD"

    /**
     * Working precision for intermediate arithmetic.
     *
     * Division happens at more digits than money has, so a bill is not the accumulation of a
     * dozen roundings; the figure is rounded once, when it becomes something a guest is asked
     * to pay.
     */
    private const val WORKING_SCALE = SCALE + 6

    private const val QUANTITY_SCALE = 6

    val ZERO: BigDecimal = BigDecimal.ZERO.setScale(SCALE)
    private val HUNDRED = BigDecimal("100")

    fun of(value: String): BigDecimal = BigDecimal(value).setScale(SCALE, RoundingMode.HALF_UP)

    fun ofMinor(minor: Long): BigDecimal = BigDecimal.valueOf(minor, SCALE)

    fun toMinor(value: BigDecimal): Long = value.setScale(SCALE, RoundingMode.HALF_UP).unscaledValue().toLong()

    fun round(value: BigDecimal): BigDecimal = value.setScale(SCALE, RoundingMode.HALF_UP)

    fun percentOf(
        value: BigDecimal,
        percent: BigDecimal,
    ): BigDecimal = round(value.multiply(percent).divide(HUNDRED, WORKING_SCALE, RoundingMode.HALF_UP))

    /**
     * The tax already inside a gross figure.
     *
     * Menu prices in Serbia include PDV: the number on the menu is what the guest pays, and
     * the receipt shows how much of it was tax. Adding tax on top would overcharge every guest
     * by the rate.
     */
    fun taxWithin(
        gross: BigDecimal,
        percent: BigDecimal,
    ): BigDecimal {
        if (percent.signum() == 0) return ZERO
        val divisor = BigDecimal.ONE.add(percent.divide(HUNDRED, WORKING_SCALE, RoundingMode.HALF_UP))
        val net = gross.divide(divisor, WORKING_SCALE, RoundingMode.HALF_UP)
        return round(gross.subtract(net))
    }

    /**
     * Splits an amount into [ways] parts that sum exactly back to it.
     *
     * The remainder goes one minor unit at a time to the earliest parts, so three ways of
     * 100.00 is 33.34 + 33.33 + 33.33 rather than three of 33.33 and a lost cent. Which part
     * carries the extra is arbitrary but fixed, so the same bill splits the same way twice.
     */
    fun divide(
        amount: BigDecimal,
        ways: Int,
    ): List<BigDecimal> = divide(amount, ways, SCALE)

    /** The same for how much of a dish goes on each bill, which is counted more finely than money. */
    fun divideQuantity(
        quantity: BigDecimal,
        ways: Int,
    ): List<BigDecimal> = divide(quantity, ways, QUANTITY_SCALE)

    private fun divide(
        amount: BigDecimal,
        ways: Int,
        scale: Int,
    ): List<BigDecimal> {
        require(ways >= 1) { "cannot split into $ways ways" }
        val base = amount.divide(BigDecimal(ways), scale, RoundingMode.DOWN)
        val smallest = BigDecimal.ONE.movePointLeft(scale)
        val extra =
            amount
                .subtract(base.multiply(BigDecimal(ways)))
                .divide(smallest, 0, RoundingMode.HALF_UP)
                .toInt()
        return (0 until ways).map { index -> if (index < extra) base.add(smallest) else base }
    }

    /**
     * Spreads an amount across weights so the parts sum exactly to it.
     *
     * Used to apportion a bill-level discount over its lines: each line's share is
     * proportional to what it contributed, and the rounding difference goes to the largest
     * remainders rather than being dropped. Between equal remainders it goes to whoever comes
     * first in [turns], lowest number first.
     */
    fun apportion(
        amount: BigDecimal,
        weights: List<BigDecimal>,
        turns: List<BigDecimal> = weights.map { ZERO },
    ): List<BigDecimal> {
        val total = weights.fold(BigDecimal.ZERO, BigDecimal::add)
        if (total.signum() == 0 || weights.isEmpty()) return weights.map { ZERO }

        val exact = weights.map { amount.multiply(it).divide(total, WORKING_SCALE, RoundingMode.HALF_UP) }
        val floored = exact.map { it.setScale(SCALE, RoundingMode.DOWN) }
        var remaining = toMinor(amount) - floored.sumOf(::toMinor)

        val order = exact.indices.sortedWith(compareByDescending<Int> { exact[it].subtract(floored[it]) }.thenBy { turns[it] })
        val result = floored.toMutableList()
        var index = 0
        while (remaining > 0 && order.isNotEmpty()) {
            val target = order[index % order.size]
            result[target] = result[target].add(ofMinor(1))
            remaining--
            index++
        }
        return result
    }
}
