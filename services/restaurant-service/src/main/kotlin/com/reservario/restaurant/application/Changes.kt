package com.reservario.restaurant.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.Restaurant
import com.reservario.restaurant.infrastructure.RestaurantRepository
import org.springframework.stereotype.Component
import java.util.UUID

/** Whether somebody may change something about a restaurant. Once it has closed for good, nobody may. */
@Component
class Changes(
    private val permissions: PermissionEvaluator,
    private val restaurants: RestaurantRepository,
) {
    fun require(
        caller: AccessToken,
        permission: String,
        restaurantId: UUID,
    ): Restaurant {
        permissions.require(caller, permission, restaurantId)
        val restaurant = restaurants.require(restaurantId)
        if (restaurant.status == Restaurant.RETIRED) {
            throw DomainError.Conflict("Restoran je zauvek zatvoren i više se ne može menjati")
        }
        return restaurant
    }
}
