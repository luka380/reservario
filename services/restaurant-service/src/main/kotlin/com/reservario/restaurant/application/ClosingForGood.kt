package com.reservario.restaurant.application

import com.reservario.platform.core.error.DomainError
import com.reservario.platform.security.AccessToken
import com.reservario.restaurant.domain.Restaurant
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.util.UUID

/** What the services that know the guests can say about a restaurant right now. */
interface GuestsInside {
    /** The tables where somebody is sitting. When there are none, nobody can sit down for a while. */
    suspend fun stopSeating(restaurantId: UUID): List<String>

    suspend fun resumeSeating(restaurantId: UUID)

    /** The tables whose bill is still open, also when the guests have gone. */
    suspend fun tablesWithOpenBill(restaurantId: UUID): List<String>
}

/**
 * Closes a restaurant for good, once everybody has paid and gone.
 *
 * The others are asked before the transaction starts, so that it waits for nobody. When one of
 * them does not answer the restaurant stays open: this can wait, and it cannot be undone.
 */
@Service
class ClosingForGood(
    private val restaurants: RestaurantAppService,
    private val changes: Changes,
    private val inside: GuestsInside,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    suspend fun close(
        caller: AccessToken,
        id: UUID,
        expectedVersion: Int,
        change: (Restaurant) -> Restaurant,
    ): Restaurant {
        changes.require(caller, "restaurant:write", id)
        val occupied = inside.stopSeating(id)
        try {
            val open = (occupied + inside.tablesWithOpenBill(id)).distinct().sorted()
            if (open.isNotEmpty()) {
                throw DomainError.Conflict("Pre zatvaranja naplatite račune i oslobodite stolove: ${open.joinToString()}")
            }
            return restaurants.close(caller, id, expectedVersion, change)
        } catch (failure: Exception) {
            if (occupied.isEmpty()) resume(id)
            throw failure
        }
    }

    private suspend fun resume(id: UUID) {
        try {
            inside.resumeSeating(id)
        } catch (failure: Exception) {
            log.warn("restaurant {} stays open, and seats people again in a minute", id, failure)
        }
    }
}
