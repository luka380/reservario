package com.reservario.restaurant

import com.google.protobuf.Empty
import com.reservario.contracts.ordering.v1.ListOpenSessionsRequest
import com.reservario.contracts.ordering.v1.ListOpenSessionsResponse
import com.reservario.contracts.ordering.v1.OrderServiceGrpcKt
import com.reservario.contracts.ordering.v1.TableSession
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.contracts.reservation.v1.ResumeSeatingRequest
import com.reservario.contracts.reservation.v1.StopSeatingRequest
import com.reservario.contracts.reservation.v1.StopSeatingResponse
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.GrpcServerRunner
import io.grpc.Status
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

/** Stands in for reservation-service and ordering-service: who is still inside, as a test says. */
object Neighbours {
    data class Asked(
        val what: String,
        val token: String?,
    )

    val occupied = ConcurrentHashMap<UUID, List<String>>()
    val unpaid = ConcurrentHashMap<UUID, List<String>>()
    val tillDown: MutableSet<UUID> = ConcurrentHashMap.newKeySet()
    private val calls = ConcurrentHashMap<UUID, MutableList<Asked>>()

    val port: Int by lazy { GrpcServerRunner(port = 0, services = listOf(Reservations(), Orders())).also { it.start() }.boundPort }

    fun askedAbout(restaurantId: UUID): List<Asked> = calls[restaurantId].orEmpty()

    private fun note(
        restaurantId: String,
        what: String,
    ): UUID =
        UUID.fromString(restaurantId).also {
            calls.computeIfAbsent(it) { CopyOnWriteArrayList() } += Asked(what, CallContext.token())
        }

    private class Reservations : ReservationServiceGrpcKt.ReservationServiceCoroutineImplBase() {
        override suspend fun stopSeating(request: StopSeatingRequest): StopSeatingResponse {
            val restaurant = note(request.restaurantId.value, "stop")
            return StopSeatingResponse.newBuilder().addAllOccupiedTables(occupied[restaurant].orEmpty()).build()
        }

        override suspend fun resumeSeating(request: ResumeSeatingRequest): Empty {
            note(request.restaurantId.value, "resume")
            return Empty.getDefaultInstance()
        }
    }

    private class Orders : OrderServiceGrpcKt.OrderServiceCoroutineImplBase() {
        override suspend fun listOpenSessions(request: ListOpenSessionsRequest): ListOpenSessionsResponse {
            val restaurant = note(request.restaurantId.value, "bills")
            if (restaurant in tillDown) throw Status.UNAVAILABLE.asRuntimeException()
            val sessions = unpaid[restaurant].orEmpty().map { TableSession.newBuilder().addTableLabels(it).build() }
            return ListOpenSessionsResponse.newBuilder().addAllSessions(sessions).build()
        }
    }
}
