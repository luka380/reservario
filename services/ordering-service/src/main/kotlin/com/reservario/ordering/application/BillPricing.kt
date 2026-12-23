package com.reservario.ordering.application

import com.reservario.ordering.domain.BillAllocator
import com.reservario.ordering.domain.BillCalculator
import com.reservario.ordering.domain.BillContents
import com.reservario.ordering.domain.BillShare
import com.reservario.ordering.domain.BilledLine
import com.reservario.ordering.domain.Money
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.ordering.infrastructure.BillingRepository
import com.reservario.ordering.infrastructure.Session
import org.springframework.stereotype.Component
import java.util.UUID

/** What each of a table's bills comes to, worked out from the whole table at once. */
@Component
class BillPricing(
    private val bills: BillingRepository,
) {
    /** Works out every open bill again from its lines and its discounts. One that is paid is history. */
    fun recalculate(session: Session): List<BillRow> {
        val rows = bills.billsOf(session.id)
        val allocated = allocate(session, rows)
        val serviceCharge = bills.serviceChargePercent(session.restaurantId)
        val open = rows.filter { it.isOpen }
        val contents = open.map { bill -> BillContents(allocated[bill.id].orEmpty(), bill.discounts.filter { it.orderLineId == null }) }
        val totals = open.map { it.id }.zip(BillCalculator.totals(contents, serviceCharge)).toMap()
        val current =
            rows.map { bill ->
                val now = totals[bill.id] ?: bill.totals
                if (now != bill.totals) bills.saveTotals(bill.id, now)
                bill.copy(totals = now)
            }
        return priced(session, current, allocated)
    }

    private fun allocate(
        session: Session,
        rows: List<BillRow>,
    ): Map<UUID, List<BilledLine>> =
        BillAllocator.allocate(
            lines = session.allLines(),
            shares = rows.flatMap { bill -> bill.lines.map { BillShare(bill.id, it.orderLineId, it.quantityShare) } },
            discounts = rows.flatMap { it.discounts }.distinctBy { it.id },
        )

    /** The bills with what each of their lines comes to written beside it. */
    fun priced(
        session: Session,
        rows: List<BillRow>,
        allocated: Map<UUID, List<BilledLine>> = allocate(session, rows),
    ): List<BillRow> =
        rows.map { bill ->
            val gross = allocated[bill.id].orEmpty().associate { it.line.id to it.gross }
            bill.copy(lines = bill.lines.map { it.copy(gross = gross[it.orderLineId] ?: Money.ZERO) })
        }

    fun require(
        session: Session,
        billId: UUID,
    ): BillRow = priced(session, bills.billsOf(session.id)).first { it.id == billId }
}
