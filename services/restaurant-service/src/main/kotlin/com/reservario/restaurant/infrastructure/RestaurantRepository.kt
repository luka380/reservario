package com.reservario.restaurant.infrastructure

import com.reservario.platform.core.error.DomainError
import com.reservario.restaurant.domain.Restaurant
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

@Repository
class RestaurantRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(restaurant: Restaurant) {
        jdbc
            .sql(
                """
                INSERT INTO restaurant (id, slug, name, description, timezone, currency, locale, phone, email,
                                        address_line, city, booking_horizon_days, min_party_size, max_party_size,
                                        owner_user_id, status)
                VALUES (:id, :slug, :name, :description, :timezone, :currency, :locale, :phone, :email,
                        :addressLine, :city, :horizon, :minParty, :maxParty, :owner, :status)
                """.trimIndent(),
            ).param("id", restaurant.id)
            .param("slug", restaurant.slug)
            .param("name", restaurant.name)
            .param("description", restaurant.description)
            .param("timezone", restaurant.timezone)
            .param("currency", restaurant.currency)
            .param("locale", restaurant.locale)
            .param("phone", restaurant.phone)
            .param("email", restaurant.email)
            .param("addressLine", restaurant.addressLine)
            .param("city", restaurant.city)
            .param("horizon", restaurant.bookingHorizonDays)
            .param("minParty", restaurant.minPartySize)
            .param("maxParty", restaurant.maxPartySize)
            .param("owner", restaurant.ownerUserId)
            .param("status", restaurant.status)
            .update()
    }

    fun findById(id: UUID): Restaurant? =
        jdbc
            .sql("SELECT * FROM restaurant WHERE id = :id")
            .param("id", id)
            .query(::map)
            .optional()
            .orElse(null)

    fun findBySlug(slug: String): Restaurant? =
        jdbc
            .sql("SELECT * FROM restaurant WHERE slug = :slug")
            .param("slug", slug)
            .query(::map)
            .optional()
            .orElse(null)

    fun require(id: UUID): Restaurant = findById(id) ?: throw DomainError.NotFound("restaurant", id.toString())

    fun search(
        query: String?,
        city: String?,
        limit: Int,
    ): List<Restaurant> =
        jdbc
            .sql(
                """
                SELECT * FROM restaurant
                WHERE status = 'ACTIVE'
                  -- Casts are required: PostgreSQL cannot infer the type of a bare
                  -- parameter used only in an IS NULL test.
                  AND (CAST(:query AS text) IS NULL OR name ILIKE '%' || CAST(:query AS text) || '%')
                  AND (CAST(:city AS text) IS NULL OR city ILIKE CAST(:city AS text))
                ORDER BY name
                LIMIT :limit
                """.trimIndent(),
            ).param("query", query)
            .param("city", city)
            .param("limit", limit)
            .query(::map)
            .list()

    /**
     * Optimistic locking: the update applies only if the caller saw the version it is
     * replacing, so two managers editing the same restaurant cannot silently overwrite
     * each other.
     */
    fun update(
        restaurant: Restaurant,
        expectedVersion: Int,
    ): Restaurant {
        val updated =
            jdbc
                .sql(
                    """
                    UPDATE restaurant
                    SET name = :name, description = :description, phone = :phone, email = :email,
                        address_line = :addressLine, city = :city, booking_horizon_days = :horizon,
                        min_party_size = :minParty, max_party_size = :maxParty, status = :status,
                        updated_at = now(), version = version + 1
                    WHERE id = :id AND version = :expectedVersion
                    """.trimIndent(),
                ).param("id", restaurant.id)
                .param("name", restaurant.name)
                .param("description", restaurant.description)
                .param("phone", restaurant.phone)
                .param("email", restaurant.email)
                .param("addressLine", restaurant.addressLine)
                .param("city", restaurant.city)
                .param("horizon", restaurant.bookingHorizonDays)
                .param("minParty", restaurant.minPartySize)
                .param("maxParty", restaurant.maxPartySize)
                .param("status", restaurant.status)
                .param("expectedVersion", expectedVersion)
                .update()
        if (updated == 0) {
            val actual = require(restaurant.id)
            throw DomainError.StaleVersion(expectedVersion, actual.version)
        }
        return require(restaurant.id)
    }

    @Suppress("UNUSED_PARAMETER")
    private fun map(
        rs: ResultSet,
        rowNum: Int,
    ) = Restaurant(
        id = rs.getObject("id", UUID::class.java),
        slug = rs.getString("slug"),
        name = rs.getString("name"),
        description = rs.getString("description"),
        timezone = rs.getString("timezone"),
        currency = rs.getString("currency"),
        locale = rs.getString("locale"),
        phone = rs.getString("phone"),
        email = rs.getString("email"),
        addressLine = rs.getString("address_line"),
        city = rs.getString("city"),
        bookingHorizonDays = rs.getInt("booking_horizon_days"),
        minPartySize = rs.getInt("min_party_size"),
        maxPartySize = rs.getInt("max_party_size"),
        ownerUserId = rs.getObject("owner_user_id", UUID::class.java),
        status = rs.getString("status"),
        version = rs.getInt("version"),
    )
}
