package com.reservario.restaurant.infrastructure

import com.reservario.contracts.restaurant.v1.BusinessDayMaterialized
import com.reservario.contracts.restaurant.v1.BusinessDayOverridden
import com.reservario.contracts.restaurant.v1.TurnTimesChanged
import com.reservario.restaurant.domain.TurnTimeBand
import org.springframework.stereotype.Component
import java.util.UUID

@Component
class ScheduleEventPublisher(
    private val events: RestaurantEvents,
) {
    fun dayMaterialized(
        restaurantId: UUID,
        day: StoredDay,
    ) {
        events.publish(
            eventType = "businessday.materialized",
            restaurantId = restaurantId,
            streamId = day.id,
            payload =
                BusinessDayMaterialized
                    .newBuilder()
                    .setRestaurantId(ProtoMappers.uuid(restaurantId))
                    .setDay(ProtoMappers.businessDay(day))
                    .build(),
        )
    }

    fun dayOverridden(
        restaurantId: UUID,
        day: StoredDay,
        byRole: String,
    ) {
        events.publish(
            eventType = if (byRole == "STAFF") "businessday.today.edited" else "businessday.overridden",
            restaurantId = restaurantId,
            streamId = day.id,
            payload =
                BusinessDayOverridden
                    .newBuilder()
                    .setRestaurantId(ProtoMappers.uuid(restaurantId))
                    .setDay(ProtoMappers.businessDay(day))
                    .setEditedByRole(byRole)
                    .build(),
        )
    }

    fun turnTimesChanged(
        restaurantId: UUID,
        bands: List<TurnTimeBand>,
    ) {
        events.publish(
            eventType = "turntimes.changed",
            restaurantId = restaurantId,
            streamId = restaurantId,
            payload =
                TurnTimesChanged
                    .newBuilder()
                    .setRestaurantId(ProtoMappers.uuid(restaurantId))
                    .addAllBands(bands.map(ProtoMappers::turnTimeBand))
                    .build(),
        )
    }
}
