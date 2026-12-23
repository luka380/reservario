package com.reservario.restaurant.infrastructure

import com.reservario.restaurant.domain.ImageType
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.util.UUID

data class Photo(
    val id: UUID,
    val caption: String?,
)

class PhotoContent(
    val contentType: String,
    val content: ByteArray,
)

@Repository
class PhotoRepository(
    private val jdbc: JdbcClient,
) {
    fun list(restaurantId: UUID): List<Photo> =
        jdbc
            .sql("SELECT id, caption FROM restaurant_photo WHERE restaurant_id = :restaurant AND status = 'ACTIVE' ORDER BY created_at")
            .param("restaurant", restaurantId)
            .query { rs, _ -> Photo(rs.getObject("id", UUID::class.java), rs.getString("caption")) }
            .list()

    fun content(
        restaurantId: UUID,
        id: UUID,
    ): PhotoContent? =
        jdbc
            .sql(
                """
                SELECT content_type, content FROM restaurant_photo
                WHERE id = :id AND restaurant_id = :restaurant AND status = 'ACTIVE'
                """.trimIndent(),
            ).param("id", id)
            .param("restaurant", restaurantId)
            .query { rs, _ -> PhotoContent(rs.getString("content_type"), rs.getBytes("content")) }
            .optional()
            .orElse(null)

    fun insert(
        restaurantId: UUID,
        photo: Photo,
        type: ImageType,
        content: ByteArray,
    ) {
        jdbc
            .sql(
                """
                INSERT INTO restaurant_photo (id, restaurant_id, caption, content_type, content)
                VALUES (:id, :restaurant, :caption, :type, :content)
                """.trimIndent(),
            ).param("id", photo.id)
            .param("restaurant", restaurantId)
            .param("caption", photo.caption)
            .param("type", type.contentType)
            .param("content", content)
            .update()
    }

    fun retire(
        restaurantId: UUID,
        id: UUID,
    ): Boolean =
        jdbc
            .sql("UPDATE restaurant_photo SET status = 'RETIRED' WHERE id = :id AND restaurant_id = :restaurant AND status = 'ACTIVE'")
            .param("id", id)
            .param("restaurant", restaurantId)
            .update() > 0
}
