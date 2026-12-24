package com.reservario.ordering.api

import com.reservario.contracts.ordering.v1.ApplyDiscountRequest
import com.reservario.contracts.ordering.v1.BillingServiceGrpcKt
import com.reservario.contracts.ordering.v1.BillingSettings
import com.reservario.contracts.ordering.v1.GetBillingSettingsRequest
import com.reservario.contracts.ordering.v1.GetBillsRequest
import com.reservario.contracts.ordering.v1.GetBillsResponse
import com.reservario.contracts.ordering.v1.GetReceiptRequest
import com.reservario.contracts.ordering.v1.GetTakingsRequest
import com.reservario.contracts.ordering.v1.IssueReceiptRequest
import com.reservario.contracts.ordering.v1.ListReceiptsRequest
import com.reservario.contracts.ordering.v1.ListReceiptsResponse
import com.reservario.contracts.ordering.v1.RefundPaymentRequest
import com.reservario.contracts.ordering.v1.RemoveDiscountRequest
import com.reservario.contracts.ordering.v1.ReprintReceiptRequest
import com.reservario.contracts.ordering.v1.SplitBillRequest
import com.reservario.contracts.ordering.v1.TakePaymentRequest
import com.reservario.contracts.ordering.v1.UpdateBillingSettingsRequest
import com.reservario.ordering.api.OrderingProtos.toDecimal
import com.reservario.ordering.api.OrderingProtos.toLocalDateOrNull
import com.reservario.ordering.api.OrderingProtos.toUuidOrNull
import com.reservario.ordering.application.BillingAppService
import com.reservario.ordering.application.ItemAssignment
import com.reservario.ordering.application.OrderAppService
import com.reservario.ordering.application.ReceiptAppService
import com.reservario.ordering.application.ReportAppService
import com.reservario.ordering.domain.Discount
import com.reservario.ordering.domain.DiscountKind
import com.reservario.ordering.infrastructure.BillRow
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.UUID
import com.reservario.contracts.common.v1.Money as ProtoMoney
import com.reservario.contracts.ordering.v1.Bill as ProtoBill
import com.reservario.contracts.ordering.v1.Receipt as ProtoReceipt
import com.reservario.contracts.ordering.v1.Takings as ProtoTakings

@Component
class BillingGrpcService(
    private val billing: BillingAppService,
    private val receipts: ReceiptAppService,
    private val orders: OrderAppService,
    private val reports: ReportAppService,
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
                            quantityShare = OrderingProtos.decimal(it.quantityShare, "quantityShare"),
                        )
                    },
                )
            response(sessionId, bills)
        }

    override suspend fun applyDiscount(request: ApplyDiscountRequest): ProtoBill =
        mapDomainErrors {
            val sessionId = requireId(request.sessionId.toUuidOrNull())
            val discount =
                Discount(
                    kind =
                        runCatching { DiscountKind.valueOf(request.kind) }
                            .getOrElse { throw DomainError.Invalid("kind", "Popust je PERCENT ili AMOUNT") },
                    value = OrderingProtos.decimal(request.value, "value"),
                    reason = request.reason.trim(),
                    orderLineId = request.orderLineId.toUuidOrNull(),
                )
            single(billing.applyDiscount(caller.require(), sessionId, requireId(request.billId.toUuidOrNull()), discount))
        }

    override suspend fun removeDiscount(request: RemoveDiscountRequest): GetBillsResponse =
        mapDomainErrors {
            val sessionId = requireId(request.sessionId.toUuidOrNull())
            response(sessionId, billing.removeDiscount(caller.require(), sessionId, requireId(request.discountId.toUuidOrNull())))
        }

    override suspend fun getBillingSettings(request: GetBillingSettingsRequest): BillingSettings =
        mapDomainErrors {
            settings(billing.serviceCharge(caller.require(), requireId(request.restaurantId.toUuidOrNull())))
        }

    override suspend fun updateBillingSettings(request: UpdateBillingSettingsRequest): BillingSettings =
        mapDomainErrors {
            settings(
                billing.setServiceCharge(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    OrderingProtos.decimal(request.serviceChargePercent, "serviceChargePercent"),
                ),
            )
        }

    private fun settings(serviceCharge: BigDecimal): BillingSettings =
        BillingSettings.newBuilder().setServiceChargePercent(serviceCharge.toPlainString()).build()

    override suspend fun getTakings(request: GetTakingsRequest): ProtoTakings =
        mapDomainErrors {
            val from = request.from.toLocalDateOrNull() ?: throw DomainError.Invalid("from", "Obavezan")
            val to = request.to.toLocalDateOrNull() ?: throw DomainError.Invalid("to", "Obavezan")
            OrderingProtos.takings(reports.takings(caller.require(), requireId(request.restaurantId.toUuidOrNull()), from, to))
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
                    currency = currencyOf(request.amount, request.tendered),
                )
            single(bill)
        }

    override suspend fun refundPayment(request: RefundPaymentRequest): ProtoBill =
        mapDomainErrors {
            single(
                billing.refund(
                    caller = caller.require(),
                    paymentId = requireId(request.paymentId.toUuidOrNull()),
                    asked = if (request.hasAmount()) request.amount.toDecimal() else null,
                    reason = request.reason,
                    currency = currencyOf(request.amount),
                ),
            )
        }

    /** The one currency these amounts are in, or null when they do not say. */
    private fun currencyOf(vararg amounts: ProtoMoney): String? {
        val named = amounts.map { it.currency }.filter { it.isNotBlank() }.distinct()
        if (named.size > 1) throw DomainError.Invalid("currency", "Svi iznosi moraju biti u istoj valuti")
        return named.firstOrNull()
    }

    override suspend fun listReceipts(request: ListReceiptsRequest): ListReceiptsResponse =
        mapDomainErrors {
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            val found = receipts.issuedOn(caller.require(), requireId(request.restaurantId.toUuidOrNull()), date)
            ListReceiptsResponse.newBuilder().addAllReceipts(found.map(OrderingProtos::receiptSummary)).build()
        }

    override suspend fun issueReceipt(request: IssueReceiptRequest): ProtoReceipt =
        mapDomainErrors {
            OrderingProtos.receipt(receipts.issue(caller.require(), requireId(request.billId.toUuidOrNull())))
        }

    override suspend fun getReceipt(request: GetReceiptRequest): ProtoReceipt =
        mapDomainErrors {
            OrderingProtos.receipt(receipts.receipt(caller.require(), requireId(request.billId.toUuidOrNull())))
        }

    override suspend fun reprintReceipt(request: ReprintReceiptRequest): ProtoReceipt =
        mapDomainErrors {
            OrderingProtos.receipt(receipts.reprint(caller.require(), requireId(request.billId.toUuidOrNull())))
        }

    private fun response(
        sessionId: UUID,
        bills: List<BillRow>,
    ): GetBillsResponse {
        val session = orders.get(sessionId)
        return GetBillsResponse.newBuilder().addAllBills(bills.map { OrderingProtos.bill(it, session) }).build()
    }

    private fun single(bill: BillRow): ProtoBill = OrderingProtos.bill(bill, orders.get(bill.sessionId))

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")
}
