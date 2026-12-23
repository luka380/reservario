package com.reservario.reservation.infrastructure

import com.reservario.platform.core.id.Uuid7
import com.reservario.reservation.domain.Guest
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.util.UUID

@Repository
class GuestRepository(
    private val jdbc: JdbcClient,
) {
    /**
     * Finds the guest behind a booking, or creates one.
     *
     * Somebody signed in is matched by their account and nothing else. The phone number in the
     * form is only what they typed: matching on it would hand them the record, and with it the
     * bookings, of whoever that number belongs to. For the same reason a host's booking is
     * matched by phone, then email, among guests without an account.
     */
    fun findOrCreate(
        restaurantId: UUID,
        userId: UUID?,
        fullName: String,
        phone: String?,
        email: String?,
    ): Guest {
        if (userId != null) {
            byUser(restaurantId, userId)?.let { return it }
        } else {
            phone?.takeIf(String::isNotBlank)?.let { value -> byPhone(restaurantId, value)?.let { return it } }
            email?.takeIf(String::isNotBlank)?.let { value -> byEmail(restaurantId, value)?.let { return it } }
        }

        val guest =
            Guest(
                id = Uuid7.generate(),
                userId = userId,
                fullName = fullName,
                phone = phone?.takeIf(String::isNotBlank),
                email = email?.takeIf(String::isNotBlank),
            )
        insert(restaurantId, guest)
        return guest
    }

    fun insert(
        restaurantId: UUID,
        guest: Guest,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO guest (id, restaurant_id, user_id, full_name, phone, email, tags, note)
                VALUES (:id, :restaurant, :user, :name, :phone, :email, :tags, :note)
                """.trimIndent(),
            ).param("id", guest.id)
            .param("restaurant", restaurantId)
            .param("user", guest.userId)
            .param("name", guest.fullName)
            .param("phone", guest.phone)
            .param("email", guest.email)
            .param("tags", guest.tags.toTypedArray())
            .param("note", guest.note)
            .update()
    }

    fun update(
        restaurantId: UUID,
        guest: Guest,
    ) {
        jdbc
            .sql(
                """
                UPDATE guest
                SET full_name = :name, phone = :phone, email = :email, tags = :tags, note = :note,
                    updated_at = now()
                WHERE id = :id AND restaurant_id = :restaurant
                """.trimIndent(),
            ).param("id", guest.id)
            .param("restaurant", restaurantId)
            .param("name", guest.fullName)
            .param("phone", guest.phone)
            .param("email", guest.email)
            .param("tags", guest.tags.toTypedArray())
            .param("note", guest.note)
            .update()
    }

    /** All of them in one query, for a day's worth of bookings. */
    fun findAll(ids: Collection<UUID>): Map<UUID, Guest> =
        if (ids.isEmpty()) {
            emptyMap()
        } else {
            jdbc
                .sql("SELECT * FROM guest WHERE id IN (:ids)")
                .param("ids", ids)
                .query(::map)
                .list()
                .associateBy { it.id }
        }

    fun find(id: UUID): Guest? =
        jdbc
            .sql("SELECT * FROM guest WHERE id = :id")
            .param("id", id)
            .query(::map)
            .optional()
            .orElse(null)

    fun findAt(
        restaurantId: UUID,
        id: UUID,
    ): Guest? =
        jdbc
            .sql("SELECT * FROM guest WHERE id = :id AND restaurant_id = :restaurant")
            .param("id", id)
            .param("restaurant", restaurantId)
            .query(::map)
            .optional()
            .orElse(null)

    fun search(
        restaurantId: UUID,
        query: String?,
        limit: Int,
    ): List<Guest> =
        jdbc
            .sql(
                """
                SELECT * FROM guest
                WHERE restaurant_id = :restaurant
                  AND (CAST(:query AS text) IS NULL
                       OR full_name ILIKE '%' || CAST(:query AS text) || '%'
                       OR phone ILIKE '%' || CAST(:query AS text) || '%'
                       OR email ILIKE '%' || CAST(:query AS text) || '%')
                ORDER BY full_name
                LIMIT :limit
                """.trimIndent(),
            ).param("restaurant", restaurantId)
            .param("query", query)
            .param("limit", limit)
            .query(::map)
            .list()

    fun recordVisit(guestId: UUID) {
        jdbc
            .sql("UPDATE guest SET visits_count = visits_count + 1, last_visit_at = now() WHERE id = :id")
            .param("id", guestId)
            .update()
    }

    fun recordNoShow(guestId: UUID) {
        jdbc
            .sql("UPDATE guest SET no_show_count = no_show_count + 1 WHERE id = :id")
            .param("id", guestId)
            .update()
    }

    /** It turned out that they came. */
    fun forgiveNoShow(guestId: UUID) {
        jdbc
            .sql("UPDATE guest SET no_show_count = greatest(no_show_count - 1, 0) WHERE id = :id")
            .param("id", guestId)
            .update()
    }

    private fun byUser(
        restaurantId: UUID,
        userId: UUID,
    ) = jdbc
        .sql("SELECT * FROM guest WHERE restaurant_id = :restaurant AND user_id = :user ORDER BY created_at LIMIT 1")
        .param("restaurant", restaurantId)
        .param("user", userId)
        .query(::map)
        .optional()
        .orElse(null)

    private fun byPhone(
        restaurantId: UUID,
        phone: String,
    ) = jdbc
        .sql("SELECT * FROM guest WHERE restaurant_id = :restaurant AND phone = :phone AND user_id IS NULL LIMIT 1")
        .param("restaurant", restaurantId)
        .param("phone", phone)
        .query(::map)
        .optional()
        .orElse(null)

    private fun byEmail(
        restaurantId: UUID,
        email: String,
    ) = jdbc
        .sql("SELECT * FROM guest WHERE restaurant_id = :restaurant AND email = :email AND user_id IS NULL LIMIT 1")
        .param("restaurant", restaurantId)
        .param("email", email)
        .query(::map)
        .optional()
        .orElse(null)

    @Suppress("UNUSED_PARAMETER")
    private fun map(
        rs: ResultSet,
        rowNum: Int,
    ) = Guest(
        id = rs.getObject("id", UUID::class.java),
        userId = rs.getObject("user_id", UUID::class.java),
        fullName = rs.getString("full_name"),
        phone = rs.getString("phone"),
        email = rs.getString("email"),
        tags = (rs.getArray("tags")?.array as? Array<*>)?.mapNotNull { it?.toString() }.orEmpty(),
        note = rs.getString("note"),
        visitsCount = rs.getInt("visits_count"),
        noShowCount = rs.getInt("no_show_count"),
    )
}
