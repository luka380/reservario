package com.reservario.restaurant.infrastructure

import com.reservario.contracts.ordering.v1.ListOpenSessionsRequest
import com.reservario.contracts.ordering.v1.OrderServiceGrpcKt
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.contracts.reservation.v1.ResumeSeatingRequest
import com.reservario.contracts.reservation.v1.StopSeatingRequest
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.Deadline
import com.reservario.restaurant.application.GuestsInside
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import io.grpc.Metadata
import io.grpc.StatusException
import org.springframework.beans.factory.DisposableBean
import org.springframework.beans.factory.annotation.Value
import org.springframework.stereotype.Component
import java.util.UUID

/** Asks reservation-service and ordering-service, as the person who is closing the restaurant. */
@Component
class GuestsInsideClient(
    @Value("\${reservario.services.reservation}") reservation: String,
    @Value("\${reservario.services.ordering}") ordering: String,
) : GuestsInside,
    DisposableBean {
    private val channels = listOf(reservation, ordering).map(::channelTo)
    private val reservations = ReservationServiceGrpcKt.ReservationServiceCoroutineStub(channels.first())
    private val orders = OrderServiceGrpcKt.OrderServiceCoroutineStub(channels.last())

    override suspend fun stopSeating(restaurantId: UUID): List<String> {
        val request = StopSeatingRequest.newBuilder().setRestaurantId(ProtoMappers.uuid(restaurantId)).build()
        return passingOnRefusals { reservations.stopSeating(request, asCaller()) }.occupiedTablesList
    }

    override suspend fun resumeSeating(restaurantId: UUID) {
        val request = ResumeSeatingRequest.newBuilder().setRestaurantId(ProtoMappers.uuid(restaurantId)).build()
        passingOnRefusals { reservations.resumeSeating(request, asCaller()) }
    }

    override suspend fun tablesWithOpenBill(restaurantId: UUID): List<String> {
        val request = ListOpenSessionsRequest.newBuilder().setRestaurantId(ProtoMappers.uuid(restaurantId)).build()
        return passingOnRefusals { orders.listOpenSessions(request, asCaller()) }.sessionsList.flatMap { it.tableLabelsList }
    }

    /** What the other service answered is the answer here too, and one that is down is not our bug. */
    private suspend fun <T> passingOnRefusals(call: suspend () -> T): T =
        try {
            call()
        } catch (refused: StatusException) {
            throw refused.status.withCause(refused).asRuntimeException(refused.trailers)
        }

    private fun asCaller() =
        Metadata().apply {
            CallContext.token()?.let { put(CallContext.AUTH_HEADER, "Bearer $it") }
            put(CallContext.CORRELATION_HEADER, CallContext.correlationId().toString())
        }

    private fun channelTo(address: String): ManagedChannel =
        ManagedChannelBuilder
            .forTarget(address)
            .usePlaintext()
            .intercept(Deadline(PATIENCE_SECONDS))
            .build()

    override fun destroy() = channels.forEach { it.shutdownNow() }

    private companion object {
        /** The gateway gives up after eight, and up to three of these follow each other. */
        const val PATIENCE_SECONDS = 2L
    }
}
