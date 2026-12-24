package com.reservario.gateway.client

import com.reservario.contracts.identity.v1.IdentityServiceGrpcKt
import com.reservario.contracts.notification.v1.NotificationServiceGrpcKt
import com.reservario.contracts.ordering.v1.BillingServiceGrpcKt
import com.reservario.contracts.ordering.v1.MenuServiceGrpcKt
import com.reservario.contracts.ordering.v1.OrderServiceGrpcKt
import com.reservario.contracts.reservation.v1.AvailabilityServiceGrpcKt
import com.reservario.contracts.reservation.v1.ReservationServiceGrpcKt
import com.reservario.contracts.restaurant.v1.RestaurantServiceGrpcKt
import com.reservario.contracts.restaurant.v1.ScheduleServiceGrpcKt
import com.reservario.contracts.restaurant.v1.StaffServiceGrpcKt
import com.reservario.contracts.timeline.v1.TimelineServiceGrpcKt
import com.reservario.platform.grpc.Deadline
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.springframework.beans.factory.DisposableBean
import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.stereotype.Component
import java.util.concurrent.ConcurrentHashMap

/** Where each service listens, by its name. */
@ConfigurationProperties("reservario")
data class ServiceAddresses(
    val services: Map<String, Address>,
) {
    data class Address(
        val host: String,
        val port: Int,
    )
}

/**
 * Every downstream stub, in one place.
 *
 * They are coroutine stubs, so a controller waits for an answer without holding a thread.
 */
@Component
class ServiceClients(
    private val addresses: ServiceAddresses,
) : DisposableBean {
    private val channels = ConcurrentHashMap<String, ManagedChannel>()

    val identity = channelTo("identity")
    private val restaurant = channelTo("restaurant")
    private val reservation = channelTo("reservation")
    private val ordering = channelTo("ordering")

    val identityService: IdentityServiceGrpcKt.IdentityServiceCoroutineStub =
        IdentityServiceGrpcKt.IdentityServiceCoroutineStub(identity)
    val restaurantService: RestaurantServiceGrpcKt.RestaurantServiceCoroutineStub =
        RestaurantServiceGrpcKt.RestaurantServiceCoroutineStub(restaurant)
    val scheduleService: ScheduleServiceGrpcKt.ScheduleServiceCoroutineStub =
        ScheduleServiceGrpcKt.ScheduleServiceCoroutineStub(restaurant)
    val staffService: StaffServiceGrpcKt.StaffServiceCoroutineStub =
        StaffServiceGrpcKt.StaffServiceCoroutineStub(restaurant)
    val availabilityService: AvailabilityServiceGrpcKt.AvailabilityServiceCoroutineStub =
        AvailabilityServiceGrpcKt.AvailabilityServiceCoroutineStub(reservation)
    val reservationService: ReservationServiceGrpcKt.ReservationServiceCoroutineStub =
        ReservationServiceGrpcKt.ReservationServiceCoroutineStub(reservation)
    val menuService: MenuServiceGrpcKt.MenuServiceCoroutineStub =
        MenuServiceGrpcKt.MenuServiceCoroutineStub(ordering)
    val orderService: OrderServiceGrpcKt.OrderServiceCoroutineStub =
        OrderServiceGrpcKt.OrderServiceCoroutineStub(ordering)
    val billingService: BillingServiceGrpcKt.BillingServiceCoroutineStub =
        BillingServiceGrpcKt.BillingServiceCoroutineStub(ordering)
    val timelineService: TimelineServiceGrpcKt.TimelineServiceCoroutineStub =
        TimelineServiceGrpcKt.TimelineServiceCoroutineStub(channelTo("timeline"))
    val notificationService: NotificationServiceGrpcKt.NotificationServiceCoroutineStub =
        NotificationServiceGrpcKt.NotificationServiceCoroutineStub(channelTo("notification"))

    private fun channelTo(service: String): ManagedChannel =
        channels.computeIfAbsent(service) {
            val address = requireNotNull(addresses.services[it]) { "reservario.services.$it is not configured" }
            ManagedChannelBuilder
                .forAddress(address.host, address.port)
                .usePlaintext()
                // Notices a service that went away before a request has to find out.
                .keepAliveWithoutCalls(true)
                .intercept(Deadline(LONGEST_CALL))
                .build()
        }

    override fun destroy() = channels.values.forEach { it.shutdownNow() }

    private companion object {
        /** Longer than any call takes, and as long as anybody waits for a page before giving up on it. */
        const val LONGEST_CALL = 8L
    }
}
