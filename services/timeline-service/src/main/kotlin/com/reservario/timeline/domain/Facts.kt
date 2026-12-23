package com.reservario.timeline.domain

import tools.jackson.databind.JsonNode

/** The words that differ between languages and turn up in more than one sentence. */
internal interface Words {
    val nothing: String
    val noTable: String
    val noReason: String
    val aGuest: String
    val scopes: Map<String, String>
    val roles: Map<String, String>
    val methods: Map<String, String>
    val thousands: String
    val decimals: String

    fun people(count: Int): String

    fun on(item: String): String

    fun approvedBy(name: String): String
}

internal object SerbianWords : Words {
    override val nothing = "—"
    override val noTable = "bez stola"
    override val noReason = "bez navedenog razloga"
    override val aGuest = "gost"
    override val scopes = mapOf("TABLE" to "sto", "AREA" to "prostor", "SECTION" to "reon")
    override val roles =
        mapOf(
            "ADMIN" to "administrator",
            "OWNER" to "vlasnik",
            "MANAGER" to "menadžer",
            "HOST" to "domaćin",
            "SERVER" to "konobar",
            "BARTENDER" to "šanker",
            "CUSTOMER" to "gost",
        )
    override val methods = mapOf("CASH" to "gotovina", "CARD" to "kartica", "VOUCHER" to "vaučer")
    override val thousands = "."
    override val decimals = ","

    /** By the last digit: 21 osoba, 22 osobe, but 12 osoba. */
    override fun people(count: Int): String {
        val few = count % TEN in FEW && count % HUNDRED !in TEENS
        return "$count ${if (few) "osobe" else "osoba"}"
    }

    override fun on(item: String) = " na $item"

    override fun approvedBy(name: String) = " (uz odobrenje: $name)"

    private const val TEN = 10
    private const val HUNDRED = 100
    private val FEW = 2..4
    private val TEENS = 12..14
}

internal object EnglishWords : Words {
    override val nothing = "—"
    override val noTable = "no table"
    override val noReason = "no reason given"
    override val aGuest = "guest"
    override val scopes = mapOf("TABLE" to "a table", "AREA" to "an area", "SECTION" to "a section")
    override val roles =
        listOf("ADMIN", "OWNER", "MANAGER", "HOST", "SERVER", "BARTENDER", "CUSTOMER").associateWith { it.lowercase() }
    override val methods = mapOf("CASH" to "cash", "CARD" to "card", "VOUCHER" to "voucher")
    override val thousands = ","
    override val decimals = "."

    override fun people(count: Int) = "$count ${if (count == 1) "person" else "people"}"

    override fun on(item: String) = " on $item"

    override fun approvedBy(name: String) = " (approved by $name)"
}

/** An event's payload, read as the pieces a sentence is made of. */
internal class Facts(
    private val payload: JsonNode,
    private val words: Words,
    private val actor: String = "",
) {
    private val reservation = if (payload.has("reservation")) payload.path("reservation") else payload

    val booking: String get() = read(reservation, "code") ?: words.nothing
    val guest: String get() = read(reservation, "contactName") ?: words.aGuest
    val party: String get() = words.people(reservation.path("partySize").asInt(0))
    val bookedTables: String get() = list(reservation, "tableLabels", " + ") ?: words.noTable
    val sessionTables: String get() = list(payload.path("session"), "tableLabels", " + ") ?: words.noTable
    val seated: String get() = words.people(payload.path("session").path("guestCount").asInt(0))
    val items: String get() = list(payload, "itemNames", ", ") ?: words.nothing
    val reason: String get() = read(payload, "reason") ?: words.noReason
    val scope: String get() = read(payload, "scopeType").let { words.scopes[it] ?: words.nothing }
    val role: String get() = read(payload, "roleKey").let { words.roles[it] ?: it ?: words.nothing }
    val method: String get() = read(payload, "method").let { words.methods[it] ?: it ?: words.nothing }
    val onItem: String get() = read(payload, "itemName")?.let(words::on).orEmpty()

    /** Somebody with the right to may have to allow what somebody else does. */
    val approval: String
        get() = read(payload, "authorisedBy")?.takeIf { it != actor }?.let(words::approvedBy).orEmpty()

    val discount: String
        get() {
            val value = text("value")
            return if (read(payload, "kind") == "PERCENT") "$value%" else value
        }

    val day: String
        get() {
            val day = payload.path("day").path("date")
            if (day.isMissingNode) return words.nothing
            return "%02d.%02d.%d.".format(day.path("day").asInt(), day.path("month").asInt(), day.path("year").asInt())
        }

    fun text(
        field: String,
        inside: String? = null,
    ): String = read(if (inside == null) payload else payload.path(inside), field) ?: words.nothing

    fun labels(field: String): String = list(payload, field, " + ") ?: words.nothing

    fun number(field: String): Int = payload.path(field).asInt(0)

    fun flag(field: String): Boolean = payload.path(field).asBoolean(false)

    /** Money as it was recorded, in the currency it was recorded in. */
    fun money(field: String): String {
        val node = payload.path(field)
        val minor = node.path("amountMinor").asString("0").toLongOrNull() ?: 0L
        val size = kotlin.math.abs(minor)
        val grouped =
            (size / MINOR_UNITS)
                .toString()
                .reversed()
                .chunked(GROUP_SIZE)
                .joinToString(words.thousands)
                .reversed()
        val cents = (size % MINOR_UNITS).toString().padStart(CENT_DIGITS, '0')
        return "${if (minor < 0) "-" else ""}$grouped${words.decimals}$cents ${read(node, "currency") ?: "RSD"}"
    }

    private fun read(
        node: JsonNode,
        field: String,
    ): String? = node.path(field).asString("").ifBlank { null }

    private fun list(
        node: JsonNode,
        field: String,
        separator: String,
    ): String? =
        node
            .path(field)
            .mapNotNull { it.asString("").ifBlank { null } }
            .ifEmpty { null }
            ?.joinToString(separator)

    private companion object {
        const val MINOR_UNITS = 100L
        const val GROUP_SIZE = 3
        const val CENT_DIGITS = 2
    }
}
