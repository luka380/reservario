package com.reservario.ordering.api

import com.reservario.contracts.ordering.v1.ApplyDiscountRequest
import com.reservario.contracts.ordering.v1.BillingServiceGrpcKt
import com.reservario.contracts.ordering.v1.GetBillsRequest
import com.reservario.contracts.ordering.v1.GetBillsResponse
import com.reservario.contracts.ordering.v1.GetReceiptRequest
import com.reservario.contracts.ordering.v1.IssueReceiptRequest
import com.reservario.contracts.ordering.v1.ReprintReceiptRequest
import com.reservario.contracts.ordering.v1.SplitBillRequest
import com.reservario.contracts.ordering.v1.TakePaymentRequest
import com.reservario.ordering.api.OrderingProtos.toDecimal
import com.reservario.ordering.api.OrderingProtos.toUuidOrNull
import com.reservario.ordering.application.BillingAppService
import com.reservario.ordering.application.ItemAssignment
import com.reservario.ordering.application.OrderAppService
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.UUID
import com.reservario.contracts.ordering.v1.Bill as ProtoBill
import com.reservario.contracts.ordering.v1.Receipt as ProtoReceipt

@Component
class BillingGrpcService(
    private val billing: BillingAppService,
    private val orders: OrderAppService,
    private val caller: CallerResolver,
) : BillingServiceGrpcKt.BillingServiceCoroutineImplBase() {
    override suspend fun getBills(request: GetBillsRequest): GetBillsResponse =
        mapDomainErrors {
            val sessionId = requireId(request.sessionId.toUuidOrNull())
            response(sessionId, billing.billsFor(caller.require(), sessionId))
        }

    override suspend fun splitBill(request: SplitBillRequest): GetBillsResponse =
        mapDomainErrors {
            val sessionId = requireId(request.sessionId.toUuidOrNull())
            val bills =
                billing.split(
                    caller.require(),
                    sessionId,
                    request.mode.ifBlank { "EVENLY" },
                    request.ways,
                    request.assignmentsList.map {
                        ItemAssignment(
                            billNo = it.billNo,
                            orderLineId = requireId(it.orderLineId.toUuidOrNull()),
                            quantityShare = decimal(it.quantityShare, "quantityShare"),
                        )
                    },
                )
            response(sessionId, bills)
        }

    override suspend fun applyDiscount(request: ApplyDiscountRequest): ProtoBill =
        mapDomainErrors {
            val sessionId = requireId(request.sessionId.toUuidOrNull())
            val bill =
                billing.applyDiscount(
                    caller = caller.require(),
                    sessionId = sessionId,
                    billId = requireId(request.billId.toUuidOrNull()),
                    orderLineId = request.orderLineId.toUuidOrNull(),
                    kind =
                        runCatching { DiscountKind.valueOf(request.kind) }
                            .getOrElse { throw DomainError.Invalid("kind", "Popust je PERCENT ili AMOUNT") },
                    value = decimal(request.value, "value"),
                    reason = request.reason,
                )
            single(sessionId, bill)
        }

    override suspend fun takePayment(request: TakePaymentRequest): ProtoBill =
        mapDomainErrors {
            val bill =
                billing.takePayment(
                    caller = caller.require(),
                    billId = requireId(request.billId.toUuidOrNull()),
                    method = request.method,
                    amount = request.amount.toDecimal(),
                    tendered = if (request.hasTendered()) request.tendered.toDecimal() else null,
                    reference = request.reference.ifBlank { null },
                )
            single(bill.sessionId, bill)
        }

    override suspend fun issueReceipt(request: IssueReceiptRequest): ProtoReceipt =
        mapDomainErrors {
            OrderingProtos.receipt(billing.issueReceipt(caller.require(), requireId(request.billId.toUuidOrNull())))
        }

    override suspend fun getReceipt(request: GetReceiptRequest): ProtoReceipt =
        mapDomainErrors {
            OrderingProtos.receipt(billing.receipt(caller.require(), requireId(request.billId.toUuidOrNull())))
        }

    override suspend fun reprintReceipt(request: ReprintReceiptRequest): ProtoReceipt =
        mapDomainErrors {
            OrderingProtos.receipt(billing.reprint(caller.require(), requireId(request.billId.toUuidOrNull())))
        }

    /** Bill lines carry the item name and its share of the total, so a till can print them. */
    private fun response(
        sessionId: UUID,
        bills: List<BillRow>,
    ): GetBillsResponse {
        val session = orders.get(sessionId)
        val names = session.allLines().associate { it.id to it.itemName }
        return GetBillsResponse
            .newBuilder()
            .addAllBills(
                bills.map { bill ->
                    val totals =
                        bill.lines.associate { assignment ->
                            val line = session.allLines().first { it.id == assignment.orderLineId }
                            assignment.orderLineId to line.gross(assignment.quantityShare)
                        }
                    OrderingProtos.bill(bill, names, totals)
                },
            ).build()
    }

    private fun single(
        sessionId: UUID,
        bill: BillRow,
    ): ProtoBill = response(sessionId, listOf(bill)).getBills(0)

    private fun decimal(
        raw: String,
        field: String,
    ): BigDecimal =
        runCatching { BigDecimal(raw) }
            .getOrElse { throw DomainError.Invalid(field, "Neispravan broj: '$raw'") }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")
}
