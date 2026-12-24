package com.reservario.ordering.application

import com.reservario.ordering.domain.BillAllocator
import com.reservario.ordering.domain.BillCalculator
import com.reservario.ordering.domain.BillContents
import com.reservario.ordering.domain.BillShare
import com.reservario.ordering.domain.BilledLine
import com.reservario.ordering.domain.ChargedShare
import com.reservario.ordering.domain.LineStatus
import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.OrderLine
import com.reservario.ordering.infrastructure.BillLineRow
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.Session
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.UUID

/**
 * What each of a table's bills comes to.
 *
 * Bills that change together are worked out together, so that they add up. Any other bill keeps
 * the figures the guest was shown: somebody else paying is no reason to ask for a cent more.
 */
@Component
class BillPricing(
    private val bills: BillingRepository,
) {
    /** Works out the open bills on which something has changed, or every open one when [afresh]. */
    fun recalculate(
        session: Session,
        afresh: Boolean = false,
    ): List<BillRow> {
        val rows = bills.billsOf(session.id)
        val lines = session.allLines().associateBy { it.id }
        val percents = servicePercents(session, rows)
        val basis = rows.associate { it.id to basisOf(it, lines, percents.getValue(it.id)) }
        val changed = rows.filter { it.isOpen && (afresh || it.pricedFrom != basis[it.id]) }.map { it.id }.toSet()
        val withLines = withLines(rows, lines, changed)
        withLines.filter { it !in rows }.forEach { bill -> bill.lines.forEach { bills.saveLine(bill.id, it) } }

        val totals =
            withLines
                .filter { it.id in changed }
                .groupBy { percents.getValue(it.id) }
                .flatMap { (percent, pool) ->
                    pool.map { it.id }.zip(BillCalculator.totals(pool.map { contentsOf(it, lines) }, percent))
                }.toMap()
        totals.forEach { (id, now) -> bills.saveTotals(id, now, percents.getValue(id), basis.getValue(id)) }
        return shown(withLines.map { bill -> totals[bill.id]?.let { bill.copy(totals = it) } ?: bill }, lines)
    }

    /** The bills as they stand. Nothing about them is changed. */
    fun priced(
        session: Session,
        rows: List<BillRow>,
    ): List<BillRow> {
        val lines = session.allLines().associateBy { it.id }
        return shown(withLines(rows, lines, changed = emptySet()), lines)
    }

    fun require(
        session: Session,
        billId: UUID,
    ): BillRow = priced(session, bills.billsOf(session.id)).first { it.id == billId }

    /** Once somebody has paid, what the others at the table were shown keeps the service it had. */
    private fun servicePercents(
        session: Session,
        rows: List<BillRow>,
    ): Map<UUID, BigDecimal> {
        val current = bills.serviceChargePercent(session.restaurantId)
        val paying = rows.any { it.payments.isNotEmpty() }
        return rows.associate { bill -> bill.id to (bill.servicePercent?.takeIf { paying } ?: current) }
    }

    /** Everything a bill's figures depend on, written down so that a change can be seen. */
    private fun basisOf(
        bill: BillRow,
        lines: Map<UUID, OrderLine>,
        percent: BigDecimal,
    ): String {
        val shares =
            bill.lines.map { share ->
                val line = lines.getValue(share.orderLineId)
                "${line.id} ${plain(share.quantityShare)}/${plain(line.quantity)} ${plain(line.gross())} ${plain(line.taxPercent)}"
            }
        val discounts = bill.discounts.map { "${it.id} ${it.kind} ${plain(it.value)}" }
        return (listOf(plain(percent)) + shares.sorted() + discounts.sorted()).joinToString("\n")
    }

    private fun plain(value: BigDecimal): String = value.stripTrailingZeros().toPlainString()

    /** Gives a price to the lines of [changed] bills, and to any that never had one. */
    private fun withLines(
        rows: List<BillRow>,
        lines: Map<UUID, OrderLine>,
        changed: Set<UUID>,
    ): List<BillRow> {
        val (working, settled) = rows.partition { bill -> bill.id in changed || bill.lines.any { it.gross == null } }
        if (working.isEmpty()) return rows
        val allocated =
            BillAllocator.allocate(
                lines = lines.values.toList(),
                shares = working.flatMap { bill -> bill.lines.map { BillShare(bill.id, it.orderLineId, it.quantityShare) } },
                discounts = rows.flatMap { it.discounts }.distinctBy { it.id },
                charged = settled.flatMap { it.lines }.map(::chargedShare),
            )
        return rows.map { bill -> if (bill in working) bill.copy(lines = pricedLines(bill, allocated[bill.id].orEmpty())) else bill }
    }

    private fun chargedShare(line: BillLineRow) =
        ChargedShare(line.orderLineId, line.quantityShare, line.gross ?: Money.ZERO, line.discount ?: Money.ZERO)

    private fun pricedLines(
        bill: BillRow,
        allocated: List<BilledLine>,
    ): List<BillLineRow> {
        val byLine = allocated.associateBy { it.line.id }
        return bill.lines.map { line ->
            val priced = byLine[line.orderLineId]
            line.copy(gross = priced?.gross ?: Money.ZERO, discount = priced?.discount ?: Money.ZERO)
        }
    }

    private fun contentsOf(
        bill: BillRow,
        lines: Map<UUID, OrderLine>,
    ): BillContents =
        BillContents(
            lines =
                bill.lines.map {
                    BilledLine(lines.getValue(it.orderLineId), it.quantityShare, it.gross ?: Money.ZERO, it.discount ?: Money.ZERO)
                },
            discounts = bill.discounts.filter { it.orderLineId == null },
        )

    /** A dish that was taken back stays on the record of the table, and off the bill. */
    private fun shown(
        rows: List<BillRow>,
        lines: Map<UUID, OrderLine>,
    ): List<BillRow> = rows.map { bill -> bill.copy(lines = bill.lines.filter { lines[it.orderLineId]?.status != LineStatus.VOID }) }
}
