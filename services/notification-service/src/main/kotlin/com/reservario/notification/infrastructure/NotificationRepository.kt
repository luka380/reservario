package com.reservario.notification.infrastructure

import com.reservario.notification.domain.NotificationKind
import com.reservario.platform.core.id.Uuid7
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Repository
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

data class StoredNotification(
    val id: UUID,
    val userId: UUID,
    val restaurantId: UUID?,
    val kind: NotificationKind,
    val title: String,
    val body: String,
    val createdAt: Instant,
    val read: Boolean,
    val link: String? = null,
)

@Repository
class NotificationRepository(
    private val jdbc: JdbcClient,
) {
    fun insert(
        userId: UUID,
        restaurantId: UUID?,
        kind: NotificationKind,
        title: String,
        body: String,
        link: String? = null,
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO notification (id, user_id, restaurant_id, kind, title, body, link)
                VALUES (:id, :user, :restaurant, :kind, :title, :body, :link)
                """.trimIndent(),
            ).param("id", id)
            .param("user", userId)
            .param("restaurant", restaurantId)
            .param("kind", kind.name)
            .param("title", title)
            .param("body", body)
            .param("link", link)
            .update()
        return id
    }

    fun list(
        userId: UUID,
        unreadOnly: Boolean,
        limit: Int,
    ): List<StoredNotification> =
        jdbc
            .sql(
                """
                SELECT * FROM notification
                WHERE user_id = :user AND (NOT :unreadOnly OR read_at IS NULL)
                ORDER BY created_at DESC
                LIMIT :limit
                """.trimIndent(),
            ).param("user", userId)
            .param("unreadOnly", unreadOnly)
            .param("limit", limit)
            .query { rs, _ ->
                StoredNotification(
                    id = rs.getObject("id", UUID::class.java),
                    userId = rs.getObject("user_id", UUID::class.java),
                    restaurantId = rs.getObject("restaurant_id", UUID::class.java),
                    kind = NotificationKind.valueOf(rs.getString("kind")),
                    title = rs.getString("title"),
                    body = rs.getString("body"),
                    createdAt = rs.getTimestamp("created_at").toInstant(),
                    read = rs.getTimestamp("read_at") != null,
                    link = rs.getString("link"),
                )
            }.list()

    fun markRead(
        userId: UUID,
        id: UUID,
    ): Int =
        jdbc
            .sql("UPDATE notification SET read_at = now() WHERE id = :id AND user_id = :user AND read_at IS NULL")
            .param("id", id)
            .param("user", userId)
            .update()

    fun markAllRead(
        userId: UUID,
        restaurantId: UUID?,
    ): Int =
        jdbc
            .sql(
                """
                UPDATE notification SET read_at = now()
                WHERE user_id = :user AND read_at IS NULL
                  AND (CAST(:restaurant AS uuid) IS NULL OR restaurant_id = CAST(:restaurant AS uuid))
                """.trimIndent(),
            ).param("user", userId)
            .param("restaurant", restaurantId)
            .update()

    fun unreadCount(userId: UUID): Int =
        jdbc
            .sql("SELECT count(*) FROM notification WHERE user_id = :user AND read_at IS NULL")
            .param("user", userId)
            .query(Int::class.java)
            .single()
}

data class PendingEmail(
    val id: UUID,
    val to: String,
    val subject: String,
    val html: String,
    val attempts: Int,
)

@Repository
class EmailRepository(
    private val jdbc: JdbcClient,
) {
    fun queue(
        to: String,
        templateKey: String,
        subject: String,
        html: String,
        locale: String = "sr",
    ): UUID {
        val id = Uuid7.generate()
        jdbc
            .sql(
                """
                INSERT INTO email_message (id, to_address, template_key, locale, subject, body_html)
                VALUES (:id, :to, :template, :locale, :subject, :html)
                """.trimIndent(),
            ).param("id", id)
            .param("to", to)
            .param("template", templateKey)
            .param("locale", locale)
            .param("subject", subject)
            .param("html", html)
            .update()
        return id
    }

    /** Claims a batch for sending; SKIP LOCKED so several instances can drain at once. */
    fun claim(limit: Int): List<PendingEmail> =
        jdbc
            .sql(
                """
                SELECT id, to_address, subject, body_html, attempts FROM email_message
                WHERE status = 'PENDING'
                ORDER BY created_at
                FOR UPDATE SKIP LOCKED
                LIMIT :limit
                """.trimIndent(),
            ).param("limit", limit)
            .query { rs, _ ->
                PendingEmail(
                    id = rs.getObject("id", UUID::class.java),
                    to = rs.getString("to_address"),
                    subject = rs.getString("subject"),
                    html = rs.getString("body_html"),
                    attempts = rs.getInt("attempts"),
                )
            }.list()

    fun markSent(
        id: UUID,
        at: Instant,
    ) {
        jdbc
            .sql("UPDATE email_message SET status = 'SENT', sent_at = :at WHERE id = :id")
            .param("id", id)
            .param("at", Timestamp.from(at))
            .update()
    }

    fun markAttemptFailed(
        id: UUID,
        error: String,
        maxAttempts: Int,
    ) {
        jdbc
            .sql(
                """
                UPDATE email_message
                SET attempts = attempts + 1, last_error = :error,
                    status = CASE WHEN attempts + 1 >= :maxAttempts THEN 'FAILED' ELSE 'PENDING' END
                WHERE id = :id
                """.trimIndent(),
            ).param("id", id)
            .param("error", error.take(MAX_ERROR))
            .param("maxAttempts", maxAttempts)
            .update()
    }

    fun countByStatus(status: String): Int =
        jdbc
            .sql("SELECT count(*) FROM email_message WHERE status = :status")
            .param("status", status)
            .query(Int::class.java)
            .single()

    private companion object {
        const val MAX_ERROR = 2000
    }
}
