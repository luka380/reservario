package com.reservario.restaurant.application

import com.reservario.contracts.restaurant.v1.RestaurantChanged
import com.reservario.contracts.restaurant.v1.RestaurantCreated
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.core.sql.ConstraintViolations
import com.reservario.platform.security.AccessToken
import com.reservario.restaurant.domain.Restaurant
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.ReadinessRepository
import com.reservario.restaurant.infrastructure.RestaurantEvents
import com.reservario.restaurant.infrastructure.RestaurantRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

/** The restaurant itself: opening one, describing it, and deciding when the public may see it. */
@Service
class RestaurantAppService(
    private val restaurants: RestaurantRepository,
    private val readiness: ReadinessRepository,
    private val changes: Changes,
    private val events: RestaurantEvents,
) {
    /**
     * Opens a restaurant here, with the caller as its owner.
     *
     * Anybody with a confirmed address may. It starts as a draft only they can see, so there is
     * time to set it up, and there is a limit to how many one person can have.
     */
    @Transactional
    fun create(
        caller: AccessToken,
        restaurant: Restaurant,
    ): Restaurant {
        val admin = isAdmin(caller)
        if (!admin && !caller.emailVerified) {
            throw DomainError.Conflict("Prvo potvrdite email adresu, pa se ponovo prijavite")
        }
        val created =
            restaurant.copy(
                id = Uuid7.generate(),
                slug = restaurant.slug.trim().lowercase(),
                ownerUserId = caller.subject,
                status = if (admin) Restaurant.ACTIVE else Restaurant.DRAFT,
            )
        created.validate()
        restaurants.lockOwner(caller.subject)
        if (!admin && restaurants.countOwnedBy(caller.subject) >= MAX_PER_OWNER) {
            throw DomainError.Conflict("Jedan nalog može imati najviše $MAX_PER_OWNER restorana")
        }
        ConstraintViolations.translating("restaurant_slug_key", "Adresa '${created.slug}' je zauzeta. Izaberite drugu.") {
            restaurants.insert(created)
        }
        events.publish(
            "restaurant.created",
            created.id,
            created.id,
            RestaurantCreated
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(created.id))
                .setName(created.name)
                .setOwnerUserId(ProtoMappers.uuid(created.ownerUserId))
                .build(),
        )
        publish(created)
        return created
    }

    @Transactional
    fun update(
        caller: AccessToken,
        id: UUID,
        expectedVersion: Int,
        change: (Restaurant) -> Restaurant,
    ): Restaurant {
        val existing = changes.require(caller, "restaurant:write", id)
        val wanted = change(existing)
        if (wanted.status != existing.status) requireAllowed(existing, wanted.status)
        return save(wanted, expectedVersion)
    }

    /** For [ClosingForGood], which makes sure first that nobody is left inside. */
    @Transactional
    fun close(
        caller: AccessToken,
        id: UUID,
        expectedVersion: Int,
        change: (Restaurant) -> Restaurant,
    ): Restaurant = save(change(changes.require(caller, "restaurant:write", id)).copy(status = Restaurant.RETIRED), expectedVersion)

    private fun save(
        wanted: Restaurant,
        expectedVersion: Int,
    ): Restaurant {
        wanted.validate()
        return restaurants.update(wanted, expectedVersion).also(::publish)
    }

    /** A page that lets guests in before there is a table to sit at would only disappoint them. */
    private fun requireAllowed(
        restaurant: Restaurant,
        next: String,
    ) {
        if (next !in OWNER_STATUSES) {
            throw DomainError.Invalid("status", "Status se ne može promeniti u $next")
        }
        if (next != Restaurant.ACTIVE) return
        if (!readiness.hasTables(restaurant.id)) {
            throw DomainError.Conflict("Pre objavljivanja dodajte bar jedan sto")
        }
        if (!readiness.opensOnSomeDay(restaurant.id)) {
            throw DomainError.Conflict("Pre objavljivanja podesite radno vreme i objavite raspored")
        }
    }

    /** A draft exists only for the people setting it up. For everybody else there is nothing here. */
    @Transactional(readOnly = true)
    fun get(
        caller: AccessToken?,
        id: UUID,
    ): Restaurant = restaurants.findById(id)?.takeIf { visibleTo(caller, it) } ?: throw DomainError.NotFound("restaurant", id.toString())

    @Transactional(readOnly = true)
    fun getBySlug(
        caller: AccessToken?,
        slug: String,
    ): Restaurant = restaurants.findBySlug(slug)?.takeIf { visibleTo(caller, it) } ?: throw DomainError.NotFound("restaurant", slug)

    private fun visibleTo(
        caller: AccessToken?,
        restaurant: Restaurant,
    ): Boolean =
        restaurant.status == Restaurant.ACTIVE ||
            (caller != null && (restaurant.ownerUserId == caller.subject || isAdmin(caller) || caller.worksAt(restaurant.id)))

    @Transactional(readOnly = true)
    fun search(
        query: String?,
        city: String?,
        limit: Int,
    ): List<Restaurant> = restaurants.search(query, city, limit.coerceIn(1, MAX_PAGE))

    /** Where the caller works or worked, so that a screen can offer them the choice. Closed ones last. */
    @Transactional(readOnly = true)
    fun mine(caller: AccessToken): List<Restaurant> = restaurants.ofPerson(caller.subject, caller.scopes.mapNotNull { it.restaurantId })

    private fun AccessToken.worksAt(restaurantId: UUID) = scopes.any { it.restaurantId == restaurantId && it.roles.isNotEmpty() }

    private fun isAdmin(caller: AccessToken) = ADMIN_ROLE in caller.rolesAt(null)

    private fun publish(restaurant: Restaurant) {
        events.publish(
            "restaurant.changed",
            restaurant.id,
            restaurant.id,
            RestaurantChanged.newBuilder().setRestaurant(ProtoMappers.restaurant(restaurant)).build(),
        )
    }

    private companion object {
        const val ADMIN_ROLE = "ADMIN"
        const val MAX_PER_OWNER = 5
        const val MAX_PAGE = 100
        val OWNER_STATUSES = setOf(Restaurant.DRAFT, Restaurant.ACTIVE, Restaurant.SUSPENDED)
    }
}
