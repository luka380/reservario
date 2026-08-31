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
import io.grpc.ManagedChannel

/**
 * Every downstream stub, in one place.
 *
 * The stubs are coroutine-based, so a controller can await one without tying up a thread —
 * which is the whole reason the gateway is reactive: it spends its life waiting on other
 * services and holding SSE connections open.
 */
class ServiceClients(
    identity: ManagedChannel,
    restaurant: ManagedChannel,
    reservation: ManagedChannel,
    ordering: ManagedChannel,
    timeline: ManagedChannel,
    notification: ManagedChannel,
) {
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
        TimelineServiceGrpcKt.TimelineServiceCoroutineStub(timeline)
    val notificationService: NotificationServiceGrpcKt.NotificationServiceCoroutineStub =
        NotificationServiceGrpcKt.NotificationServiceCoroutineStub(notification)
}
