package com.reservario.gateway.web

import com.reservario.contracts.ordering.v1.AddLinesRequest
import com.reservario.contracts.ordering.v1.ApplyDiscountRequest
import com.reservario.contracts.ordering.v1.CloseSessionRequest
import com.reservario.contracts.ordering.v1.FireCourseRequest
import com.reservario.contracts.ordering.v1.GetBillingSettingsRequest
import com.reservario.contracts.ordering.v1.GetBillsRequest
import com.reservario.contracts.ordering.v1.GetReceiptRequest
import com.reservario.contracts.ordering.v1.GetSessionRequest
import com.reservario.contracts.ordering.v1.GetTakingsRequest
import com.reservario.contracts.ordering.v1.IssueReceiptRequest
import com.reservario.contracts.ordering.v1.ListOpenSessionsRequest
import com.reservario.contracts.ordering.v1.ListReceiptsRequest
import com.reservario.contracts.ordering.v1.RefundPaymentRequest
import com.reservario.contracts.ordering.v1.RemoveDiscountRequest
import com.reservario.contracts.ordering.v1.ReprintReceiptRequest
import com.reservario.contracts.ordering.v1.ServeLineRequest
import com.reservario.contracts.ordering.v1.SetBillRequestedRequest
import com.reservario.contracts.ordering.v1.SplitBillRequest
import com.reservario.contracts.ordering.v1.TakePaymentRequest
import com.reservario.contracts.ordering.v1.UpdateBillingSettingsRequest
import com.reservario.contracts.ordering.v1.UpdateLineRequest
import com.reservario.contracts.ordering.v1.VoidLineRequest
import com.reservario.gateway.client.ServiceClients
import com.reservario.gateway.security.Permissions
import com.reservario.gateway.security.currentCaller
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController

/**
 * Service at the table: ordering, splitting the bill, taking the money.
 *
 * Every route sits under a restaurant even though a session id would be enough on its own.
 * That is what lets the gateway pre-check a permission — roles are held *at a restaurant*,
 * and a bare session id would not say which one.
 */
@RestController
@RequestMapping("/api/restaurants/{restaurantId}")
class ServiceController(
    private val clients: ServiceClients,
    private val json: ProtoJson,
    private val permissions: Permissions,
) {
    @GetMapping("/sessions")
    suspend fun openSessions(
        @PathVariable restaurantId: String,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.ok(
            clients.orderService.listOpenSessions(
                ListOpenSessionsRequest.newBuilder().setRestaurantId(Params.uuid(restaurantId, "restaurantId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @GetMapping("/sessions/{sessionId}")
    suspend fun session(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.ok(
            clients.orderService.getSession(
                GetSessionRequest.newBuilder().setId(Params.uuid(sessionId, "sessionId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** The guests have asked for the bill, or changed their minds. */
    @PostMapping("/sessions/{sessionId}/bill-request")
    suspend fun requestBill(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @RequestParam requested: Boolean,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.ok(
            clients.orderService.setBillRequested(
                SetBillRequestedRequest
                    .newBuilder()
                    .setId(Params.uuid(sessionId, "sessionId"))
                    .setRequested(requested)
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Closes the bill, once nothing is owed on it. The booking and the table follow by themselves. */
    @PostMapping("/sessions/{sessionId}/close")
    suspend fun close(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
    ): ResponseEntity<String> {
        permissions.require("payment:take", restaurantId)
        return json.ok(
            clients.orderService.closeSession(
                CloseSessionRequest.newBuilder().setId(Params.uuid(sessionId, "sessionId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    // ---- ordering ---------------------------------------------------------

    @PostMapping("/sessions/{sessionId}/lines")
    suspend fun addLines(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.ok(
            clients.orderService.addLines(
                json
                    .parse(body, AddLinesRequest.newBuilder())
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/sessions/{sessionId}/lines/{lineId}")
    suspend fun updateLine(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @PathVariable lineId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("order:modify", restaurantId)
        return json.ok(
            clients.orderService.updateLine(
                json
                    .parse(body, UpdateLineRequest.newBuilder())
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .setLineId(Params.uuid(lineId, "lineId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * Voiding needs its own permission and a reason.
     *
     * It is the one order action that makes money disappear, so it is the one a manager
     * wants to be able to read back out of the timeline afterwards.
     */
    @DeleteMapping("/sessions/{sessionId}/lines/{lineId}")
    suspend fun voidLine(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @PathVariable lineId: String,
        @RequestBody(required = false) body: String?,
    ): ResponseEntity<String> {
        permissions.require("order:void", restaurantId)
        return json.ok(
            clients.orderService.voidLine(
                json
                    .parse(body, VoidLineRequest.newBuilder())
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .setLineId(Params.uuid(lineId, "lineId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Sends a course to the kitchen; the starters go now, the mains when they are ready. */
    @PostMapping("/sessions/{sessionId}/courses/{courseNo}/fire")
    suspend fun fireCourse(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @PathVariable courseNo: Int,
    ): ResponseEntity<String> {
        permissions.require("order:modify", restaurantId)
        return json.ok(
            clients.orderService.fireCourse(
                FireCourseRequest
                    .newBuilder()
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .setCourseNo(courseNo)
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/sessions/{sessionId}/lines/{lineId}/serve")
    suspend fun serveLine(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @PathVariable lineId: String,
    ): ResponseEntity<String> {
        permissions.require("order:modify", restaurantId)
        return json.ok(
            clients.orderService.serveLine(
                ServeLineRequest
                    .newBuilder()
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .setLineId(Params.uuid(lineId, "lineId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    // ---- the bill ---------------------------------------------------------

    @GetMapping("/sessions/{sessionId}/bills")
    suspend fun bills(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.ok(
            clients.billingService.getBills(
                GetBillsRequest.newBuilder().setSessionId(Params.uuid(sessionId, "sessionId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** Evenly between four, or item by item — the two ways a table actually asks. */
    @PostMapping("/sessions/{sessionId}/bills/split")
    suspend fun split(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("bill:split", restaurantId)
        return json.ok(
            clients.billingService.splitBill(
                json
                    .parse(body, SplitBillRequest.newBuilder())
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/sessions/{sessionId}/bills/{billId}/discount")
    suspend fun discount(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @PathVariable billId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("discount:apply", restaurantId)
        return json.ok(
            clients.billingService.applyDiscount(
                json
                    .parse(body, ApplyDiscountRequest.newBuilder())
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .setBillId(Params.uuid(billId, "billId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @DeleteMapping("/sessions/{sessionId}/discounts/{discountId}")
    suspend fun removeDiscount(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @PathVariable discountId: String,
    ): ResponseEntity<String> {
        permissions.require("discount:apply", restaurantId)
        return json.ok(
            clients.billingService.removeDiscount(
                RemoveDiscountRequest
                    .newBuilder()
                    .setSessionId(Params.uuid(sessionId, "sessionId"))
                    .setDiscountId(Params.uuid(discountId, "discountId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/payments/{paymentId}/refund")
    suspend fun refund(
        @PathVariable restaurantId: String,
        @PathVariable paymentId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("payment:refund", restaurantId)
        return json.ok(
            clients.billingService.refundPayment(
                json
                    .parse(body, RefundPaymentRequest.newBuilder())
                    .setPaymentId(Params.uuid(paymentId, "paymentId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/bills/{billId}/payments")
    suspend fun pay(
        @PathVariable restaurantId: String,
        @PathVariable billId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("payment:take", restaurantId)
        return json.ok(
            clients.billingService.takePayment(
                json
                    .parse(body, TakePaymentRequest.newBuilder())
                    .setBillId(Params.uuid(billId, "billId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    /**
     * Issues the receipt and burns its number.
     *
     * Safe to retry: the same bill issued twice returns the same receipt.
     */
    @PostMapping("/bills/{billId}/receipt")
    suspend fun issueReceipt(
        @PathVariable restaurantId: String,
        @PathVariable billId: String,
    ): ResponseEntity<String> {
        permissions.require("receipt:issue", restaurantId)
        return json.created(
            clients.billingService.issueReceipt(
                IssueReceiptRequest.newBuilder().setBillId(Params.uuid(billId, "billId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @GetMapping("/bills/{billId}/receipt")
    suspend fun receipt(
        @PathVariable restaurantId: String,
        @PathVariable billId: String,
    ): ResponseEntity<String> {
        permissions.require("receipt:issue", restaurantId)
        return json.ok(
            clients.billingService.getReceipt(
                GetReceiptRequest.newBuilder().setBillId(Params.uuid(billId, "billId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    /** A reprint is byte-identical to the original and says so on its face. */
    @PostMapping("/bills/{billId}/receipt/reprint")
    suspend fun reprint(
        @PathVariable restaurantId: String,
        @PathVariable billId: String,
    ): ResponseEntity<String> {
        permissions.require("receipt:reprint", restaurantId)
        return json.ok(
            clients.billingService.reprintReceipt(
                ReprintReceiptRequest.newBuilder().setBillId(Params.uuid(billId, "billId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @GetMapping("/receipts")
    suspend fun receipts(
        @PathVariable restaurantId: String,
        @RequestParam date: String,
    ): ResponseEntity<String> {
        permissions.require("receipt:issue", restaurantId)
        return json.ok(
            clients.billingService.listReceipts(
                ListReceiptsRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setDate(Params.date(date))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    // ---- the house --------------------------------------------------------

    @GetMapping("/billing-settings")
    suspend fun billingSettings(
        @PathVariable restaurantId: String,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.ok(
            clients.billingService.getBillingSettings(
                GetBillingSettingsRequest.newBuilder().setRestaurantId(Params.uuid(restaurantId, "restaurantId")).build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PutMapping("/billing-settings")
    suspend fun updateBillingSettings(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("price:manage", restaurantId)
        return json.ok(
            clients.billingService.updateBillingSettings(
                json
                    .parse(body, UpdateBillingSettingsRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @GetMapping("/takings")
    suspend fun takings(
        @PathVariable restaurantId: String,
        @RequestParam from: String,
        @RequestParam to: String,
    ): ResponseEntity<String> {
        permissions.require("report:view", restaurantId)
        return json.ok(
            clients.billingService.getTakings(
                GetTakingsRequest
                    .newBuilder()
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .setFrom(Params.date(from, "from"))
                    .setTo(Params.date(to, "to"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }
}
