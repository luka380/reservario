package com.reservario.gateway.web

import com.reservario.contracts.ordering.v1.AddLinesRequest
import com.reservario.contracts.ordering.v1.ApplyDiscountRequest
import com.reservario.contracts.ordering.v1.CloseSessionRequest
import com.reservario.contracts.ordering.v1.FireCourseRequest
import com.reservario.contracts.ordering.v1.GetBillsRequest
import com.reservario.contracts.ordering.v1.GetReceiptRequest
import com.reservario.contracts.ordering.v1.GetSessionRequest
import com.reservario.contracts.ordering.v1.IssueReceiptRequest
import com.reservario.contracts.ordering.v1.ListOpenSessionsRequest
import com.reservario.contracts.ordering.v1.MoveSessionRequest
import com.reservario.contracts.ordering.v1.OpenSessionRequest
import com.reservario.contracts.ordering.v1.ReprintReceiptRequest
import com.reservario.contracts.ordering.v1.ServeLineRequest
import com.reservario.contracts.ordering.v1.SplitBillRequest
import com.reservario.contracts.ordering.v1.TakePaymentRequest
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
import org.springframework.web.bind.annotation.RestController

/**
 * Service at the table: opening it, ordering on it, splitting the bill, taking the money.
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

    /** Seating a booked party or a walk-in; both end up as the same open session. */
    @PostMapping("/sessions")
    suspend fun open(
        @PathVariable restaurantId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("order:create", restaurantId)
        return json.created(
            clients.orderService.openSession(
                json
                    .parse(body, OpenSessionRequest.newBuilder())
                    .setRestaurantId(Params.uuid(restaurantId, "restaurantId"))
                    .build(),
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

    /** The party moves outside to the terrace; the bill goes with them. */
    @PostMapping("/sessions/{sessionId}/move")
    suspend fun move(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
        @RequestBody body: String,
    ): ResponseEntity<String> {
        permissions.require("order:modify", restaurantId)
        return json.ok(
            clients.orderService.moveSession(
                json
                    .parse(body, MoveSessionRequest.newBuilder())
                    .setId(Params.uuid(sessionId, "sessionId"))
                    .build(),
                currentCaller().metadata(),
            ),
        )
    }

    @PostMapping("/sessions/{sessionId}/close")
    suspend fun close(
        @PathVariable restaurantId: String,
        @PathVariable sessionId: String,
    ): ResponseEntity<String> {
        permissions.require("order:modify", restaurantId)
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
     * Receipt numbers are gapless by law, so this is the one action in the system that is
     * genuinely serialised — and the reason it is a POST that is safe to retry: the same bill
     * issued twice returns the same receipt rather than consuming a second number.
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
}
