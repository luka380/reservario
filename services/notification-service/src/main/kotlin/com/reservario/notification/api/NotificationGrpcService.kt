package com.reservario.notification.api

import com.google.protobuf.Empty
import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.PageInfo
import com.reservario.contracts.notification.v1.ListNotificationsRequest
import com.reservario.contracts.notification.v1.ListNotificationsResponse
import com.reservario.contracts.notification.v1.MarkAllReadRequest
import com.reservario.contracts.notification.v1.MarkReadRequest
import com.reservario.contracts.notification.v1.NotificationServiceGrpcKt
import com.reservario.contracts.notification.v1.UnreadCount
import com.reservario.notification.infrastructure.NotificationRepository
import com.reservario.notification.infrastructure.StoredNotification
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.JwtVerifier
import org.springframework.stereotype.Component
import java.util.UUID
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.notification.v1.Notification as ProtoNotification

/**
 * A person's own notifications, and nobody else's.
 *
 * There is no permission to check here: the recipient is taken from the verified token, never
 * from the request, so there is no way to ask for someone else's.
 */
@Component
class NotificationGrpcService(
    private val notifications: NotificationRepository,
    private val verifier: JwtVerifier,
) : NotificationServiceGrpcKt.NotificationServiceCoroutineImplBase() {
    override suspend fun list(request: ListNotificationsRequest): ListNotificationsResponse =
        mapDomainErrors {
            val userId = caller()
            val found = notifications.list(userId, request.unreadOnly, pageSize(request.page.size))
            ListNotificationsResponse
                .newBuilder()
                .addAllNotifications(found.map(::toProto))
                .setPage(PageInfo.newBuilder().setTotal(found.size).build())
                .build()
        }

    override suspend fun markRead(request: MarkReadRequest): Empty =
        mapDomainErrors {
            val id =
                request.id.value
                    .takeIf(String::isNotBlank)
                    ?.let(UUID::fromString)
                    ?: throw DomainError.Invalid("id", "Obavezan")
            notifications.markRead(caller(), id)
            Empty.getDefaultInstance()
        }

    override suspend fun markAllRead(request: MarkAllReadRequest): Empty =
        mapDomainErrors {
            notifications.markAllRead(
                caller(),
                request.restaurantId.value
                    .takeIf(String::isNotBlank)
                    ?.let(UUID::fromString),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun getUnreadCount(request: Empty): UnreadCount =
        mapDomainErrors { UnreadCount.newBuilder().setCount(notifications.unreadCount(caller())).build() }

    private fun caller(): UUID =
        verifier
            .verify(CallContext.token() ?: throw DomainError.PermissionDenied("nedostaje pristupni token"))
            .subject

    private fun toProto(notification: StoredNotification): ProtoNotification =
        ProtoNotification
            .newBuilder()
            .setId(uuid(notification.id))
            .setUserId(uuid(notification.userId))
            .apply { notification.restaurantId?.let { setRestaurantId(uuid(it)) } }
            .setKind(notification.kind.name)
            .setTitle(notification.title)
            .setBody(notification.body)
            .setCreatedAt(
                Timestamp
                    .newBuilder()
                    .setSeconds(notification.createdAt.epochSecond)
                    .setNanos(notification.createdAt.nano)
                    .build(),
            ).setRead(notification.read)
            .build()

    private fun uuid(value: UUID) = ProtoUuid.newBuilder().setValue(value.toString()).build()

    private fun pageSize(requested: Int) = if (requested in 1..MAX_PAGE) requested else DEFAULT_PAGE

    private companion object {
        const val DEFAULT_PAGE = 50
        const val MAX_PAGE = 200
    }
}
