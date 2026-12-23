package com.reservario.platform.core.error

/**
 * Every way a request can legitimately fail.
 *
 * The messages are for a person to read, in Serbian; the gateway has them in English too, in
 * `messages-en.tsv`.
 *
 * Sealed on purpose: the gRPC and HTTP mappings exhaust over this hierarchy, so adding a
 * failure mode without deciding how it reaches a caller does not compile.
 */
sealed class DomainError(
    val code: String,
    override val message: String,
    val metadata: Map<String, String> = emptyMap(),
) : RuntimeException(message) {
    /** The table was taken between the guest reading availability and pressing confirm. */
    class SlotTaken(
        alternatives: List<String> = emptyList(),
    ) : DomainError(
            code = "SLOT_TAKEN",
            message = "Sto je upravo zauzet",
            metadata = mapOf("alternatives" to alternatives.joinToString(",")),
        )

    class OutsideServiceHours(
        requested: String,
    ) : DomainError("OUTSIDE_SERVICE_HOURS", "Restoran tada ne prima goste", mapOf("requested" to requested))

    class PartyTooLarge(
        max: Int,
    ) : DomainError("PARTY_TOO_LARGE", "Nema stola za toliko gostiju", mapOf("max" to max.toString()))

    class BeyondBookingHorizon(
        horizonDays: Int,
    ) : DomainError(
            code = "BEYOND_BOOKING_HORIZON",
            message = "Za taj datum rezervacije još nisu otvorene",
            metadata = mapOf("horizonDays" to horizonDays.toString()),
        )

    class NotFound(
        entity: String,
        id: String,
    ) : DomainError("NOT_FOUND", "Nije pronađeno", mapOf("entity" to entity, "id" to id))

    /**
     * The caller is signed in but lacks the permission.
     *
     * [permission] is a catalogue key, never prose — it travels in gRPC trailers, which are
     * ASCII, and it is what the client branches on.
     */
    class PermissionDenied(
        permission: String,
    ) : DomainError("PERMISSION_DENIED", "Nemate ovlašćenje za ovu radnju", mapOf("permission" to permission))

    /**
     * We do not know who is calling, or no longer believe them.
     *
     * Distinct from [PermissionDenied] because the remedy is different: sign in again, rather
     * than ask someone for access. The reason is a sentence for a person to read, so it stays
     * in the message and out of the trailers.
     */
    class Unauthenticated(
        reason: String,
    ) : DomainError("UNAUTHENTICATED", reason)

    /** Staff may adjust today's schedule and no other day. */
    class NotToday(
        date: String,
    ) : DomainError("NOT_TODAY", "Možete menjati samo današnji raspored", mapOf("date" to date))

    class IdempotencyKeyReuse(
        key: String,
    ) : DomainError("IDEMPOTENCY_KEY_REUSE", "Isti ključ je već upotrebljen sa drugačijim zahtevom", mapOf("key" to key))

    class StaleVersion(
        expected: Int,
        actual: Int,
    ) : DomainError(
            code = "STALE_VERSION",
            message = "Neko je ovo izmenio pre vas. Osvežite stranicu.",
            metadata = mapOf("expected" to expected.toString(), "actual" to actual.toString()),
        )

    class RateLimited(
        retryAfterSeconds: Int,
    ) : DomainError(
            "RATE_LIMITED",
            "Previše zahteva. Sačekajte malo pa pokušajte ponovo.",
            mapOf("retryAfter" to retryAfterSeconds.toString()),
        )

    class Conflict(
        detail: String,
    ) : DomainError("CONFLICT", detail)

    class Invalid(
        field: String,
        detail: String,
    ) : DomainError("INVALID", detail, mapOf("field" to field))

    companion object {
        fun allCodes(): List<String> =
            listOf(
                "SLOT_TAKEN",
                "OUTSIDE_SERVICE_HOURS",
                "PARTY_TOO_LARGE",
                "BEYOND_BOOKING_HORIZON",
                "NOT_FOUND",
                "PERMISSION_DENIED",
                "UNAUTHENTICATED",
                "NOT_TODAY",
                "IDEMPOTENCY_KEY_REUSE",
                "STALE_VERSION",
                "RATE_LIMITED",
                "CONFLICT",
                "INVALID",
            )
    }
}
