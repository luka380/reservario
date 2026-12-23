package com.reservario.reservation.application

import com.reservario.platform.core.error.DomainError
import com.reservario.reservation.domain.Guest
import com.reservario.reservation.infrastructure.GuestRepository
import com.reservario.reservation.infrastructure.ReservationEventPublisher
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.util.UUID

/** What a host may write down about somebody who eats here. */
data class GuestDetails(
    val fullName: String,
    val phone: String?,
    val email: String?,
    val tags: List<String>,
    val note: String?,
)

/** The restaurant's own notes on its guests. Staff only: guests never see what is written here. */
@Service
class GuestBook(
    private val guests: GuestRepository,
    private val events: ReservationEventPublisher,
    private val transactions: TransactionTemplate,
) {
    fun search(
        restaurantId: UUID,
        query: String?,
        limit: Int,
    ): List<Guest> = guests.search(restaurantId, query?.trim()?.takeIf(String::isNotEmpty), limit)

    /** Changes a guest already in the book, or adds one when [id] is null. */
    fun save(
        restaurantId: UUID,
        id: UUID?,
        details: GuestDetails,
    ): Guest {
        validate(details)
        return transactions.execute {
            val existing =
                if (id == null) {
                    guests.findOrCreate(restaurantId, null, details.fullName, details.phone, details.email)
                } else {
                    guests.findAt(restaurantId, id) ?: throw DomainError.NotFound("guest", id.toString())
                }
            val saved =
                existing.copy(
                    fullName = details.fullName.trim(),
                    phone = details.phone,
                    email = details.email,
                    tags =
                        details.tags
                            .map(String::trim)
                            .filter(String::isNotEmpty)
                            .distinct(),
                    note = details.note,
                )
            guests.update(restaurantId, saved)
            events.guestUpserted(restaurantId, saved)
            saved
        }
    }

    private fun validate(details: GuestDetails) {
        if (details.fullName.isBlank()) throw DomainError.Invalid("fullName", "Ime je obavezno")
        BookingText.phone(details.phone)
        BookingText.email(details.email)
        if (details.fullName.length > MAX_NAME) throw DomainError.Invalid("fullName", "Ime je predugačko")
        if (details.note.orEmpty().length > MAX_NOTE) throw DomainError.Invalid("note", "Beleška je predugačka")
        if (details.tags.size > MAX_TAGS || details.tags.any { it.length > MAX_TAG }) {
            throw DomainError.Invalid("tags", "Previše oznaka, ili je neka predugačka")
        }
    }

    private companion object {
        const val MAX_NAME = 120
        const val MAX_NOTE = 1000
        const val MAX_TAGS = 10
        const val MAX_TAG = 40
    }
}
