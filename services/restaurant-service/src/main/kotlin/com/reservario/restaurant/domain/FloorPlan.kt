package com.reservario.restaurant.domain

import com.reservario.platform.core.error.DomainError
import java.time.ZoneId
import java.util.UUID

enum class TableStatus { ACTIVE, OUT_OF_SERVICE, RETIRED }

private const val MAX_LABEL = 60

enum class LifecycleStatus { ACTIVE, RETIRED }

data class Restaurant(
    val id: UUID,
    val slug: String,
    val name: String,
    val description: String? = null,
    val timezone: String = "Europe/Belgrade",
    val currency: String = "RSD",
    val locale: String = "sr-RS",
    val phone: String? = null,
    val email: String? = null,
    val addressLine: String? = null,
    val city: String? = null,
    val bookingHorizonDays: Int = 60,
    val minPartySize: Int = 1,
    val maxPartySize: Int = 20,
    val ownerUserId: UUID,
    val status: String = DRAFT,
    val version: Int = 0,
    val taxNumber: String? = null,
) {
    fun validate() {
        requireField(SLUG.matches(slug), "slug", "Adresa: 3 do 60 malih slova bez kvačica, cifara i crtica")
        requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Ime je obavezno, najviše $MAX_NAME znakova")
        requireField(description.orEmpty().length <= MAX_TEXT, "description", "Opis je predugačak")
        requireField(phone.orEmpty().length <= MAX_PHONE, "phone", "Broj telefona je predugačak")
        requireField(email == null || (email.length <= MAX_DETAIL && EMAIL.matches(email)), "email", "Email adresa nije ispravna")
        requireField(addressLine.orEmpty().length <= MAX_DETAIL, "addressLine", "Adresa je predugačka")
        requireField(city.orEmpty().length <= MAX_NAME, "city", "Ime grada je predugačko")
        requireField(
            taxNumber == null || TAX_NUMBER.matches(taxNumber),
            "taxNumber",
            "Poreski broj: 4 do 20 cifara, slova, tačaka i crtica",
        )
        requireField(timezone in ZoneId.getAvailableZoneIds(), "timezone", "Nepoznata vremenska zona: $timezone")
        requireField(CURRENCY.matches(currency), "currency", "Valuta mora biti troslovna oznaka, npr. RSD")
        requireField(bookingHorizonDays in 1..MAX_HORIZON, "bookingHorizonDays", "Rezervacije se primaju 1 do $MAX_HORIZON dana unapred")
        requireField(minPartySize >= 1, "minPartySize", "Najmanji broj gostiju je bar 1")
        requireField(maxPartySize in minPartySize..MAX_PARTY, "maxPartySize", "Najveći broj gostiju: od $minPartySize do $MAX_PARTY")
    }

    companion object {
        const val DRAFT = "DRAFT"
        const val ACTIVE = "ACTIVE"
        const val SUSPENDED = "SUSPENDED"
        const val RETIRED = "RETIRED"
        private const val MAX_NAME = 120
        private const val MAX_TEXT = 2000
        private const val MAX_DETAIL = 254
        private const val MAX_PHONE = 30
        private const val MAX_HORIZON = 365
        private const val MAX_PARTY = 200
        private val SLUG = Regex("[a-z0-9](?:[a-z0-9-]{1,58})[a-z0-9]")
        private val TAX_NUMBER = Regex("[A-Za-z0-9][A-Za-z0-9 ./-]{2,18}[A-Za-z0-9]")
        private val CURRENCY = Regex("[A-Z]{3}")
        private val EMAIL = Regex("^[^@\\s]+@[^@\\s.]+(\\.[^@\\s.]+)+$")
    }
}

/** Refuses the request, naming the field, unless [valid]. */
internal fun requireField(
    valid: Boolean,
    field: String,
    message: String,
) {
    if (!valid) throw DomainError.Invalid(field, message)
}

data class Area(
    val id: UUID,
    val name: String,
    val displayOrder: Int = 0,
    val indoor: Boolean = true,
    val smoking: Boolean = false,
    val status: LifecycleStatus = LifecycleStatus.ACTIVE,
) {
    fun validate() = requireField(name.isNotBlank() && name.length <= MAX_LABEL, "name", "Ime prostora je obavezno")
}

data class TableUnit(
    val id: UUID,
    val label: String,
    val seats: Int,
    val displayOrder: Int = 0,
    val status: LifecycleStatus = LifecycleStatus.ACTIVE,
)

data class DiningTable(
    val id: UUID,
    val areaId: UUID?,
    val label: String,
    val seatsMin: Int,
    val seatsMax: Int,
    val shape: String = "RECTANGLE",
    val posX: Double = 0.0,
    val posY: Double = 0.0,
    val width: Double = 0.0,
    val height: Double = 0.0,
    val rotation: Double = 0.0,
    val combinable: Boolean = true,
    val divisible: Boolean = false,
    val status: TableStatus = TableStatus.ACTIVE,
    val units: List<TableUnit> = emptyList(),
) {
    val isSplit: Boolean get() = units.size > 1

    fun validate() {
        requireField(label.isNotBlank() && label.length <= MAX_LABEL, "label", "Oznaka stola je obavezna")
        requireField(seatsMin >= 1, "seatsMin", "Sto prima bar jednu osobu")
        requireField(seatsMax in seatsMin..MAX_SEATS, "seatsMax", "Najviše mesta: od $seatsMin do $MAX_SEATS")
        requireField(shape in SHAPES, "shape", "Nepoznat oblik stola: $shape")
        requireField(listOf(posX, posY, width, height).all { it in 0.0..MAX_COORDINATE }, "posX", "Sto je izvan plana sale")
        requireField(rotation in -MAX_ROTATION..MAX_ROTATION, "rotation", "Ugao mora biti između -360 i 360")
    }

    companion object {
        const val WHOLE_UNIT = "whole"
        val SHAPES = setOf("RECTANGLE", "ROUND", "SQUARE", "BOOTH", "BAR")
        private const val MAX_SEATS = 100
        private const val MAX_COORDINATE = 10_000.0
        private const val MAX_ROTATION = 360.0

        /**
         * Splitting must conserve seats.
         *
         * A twelve-top divided into 6+6 still seats twelve; letting the halves sum to
         * something else would quietly change the restaurant's capacity, and availability
         * would start offering seats that do not exist.
         */
        fun validateSplit(
            table: DiningTable,
            units: List<Pair<String, Int>>,
        ) {
            if (!table.divisible) {
                throw DomainError.Invalid("tableId", "Sto ${table.label} nije deljiv")
            }
            if (units.size < 2) {
                throw DomainError.Invalid("units", "Podela zahteva bar dva dela")
            }
            if (units.map { it.first }.toSet().size != units.size) {
                throw DomainError.Invalid("units", "Oznake delova moraju biti različite")
            }
            if (units.any { it.second < 1 }) {
                throw DomainError.Invalid("units", "Svaki deo mora imati bar jedno mesto")
            }
            val total = units.sumOf { it.second }
            if (total != table.seatsMax) {
                throw DomainError.Invalid(
                    "units",
                    "Zbir mesta ($total) mora biti jednak kapacitetu stola (${table.seatsMax})",
                )
            }
        }
    }
}

data class Combination(
    val id: UUID,
    val label: String,
    val seatsMin: Int,
    val seatsMax: Int,
    val autoAssignable: Boolean = true,
    val status: LifecycleStatus = LifecycleStatus.ACTIVE,
    val unitIds: List<UUID> = emptyList(),
) {
    fun validate() {
        requireField(label.isNotBlank() && label.length <= MAX_LABEL, "label", "Naziv spoja je obavezan")
        requireField(unitIds.toSet().size >= 2, "tableUnitIds", "Spajanje zahteva bar dva dela stola")
        requireField(seatsMin >= 1, "seatsMin", "Spojeni stolovi primaju bar jednu osobu")
        requireField(seatsMax >= seatsMin, "seatsMax", "Najviše mesta ne može biti manje od najmanje")
    }
}

data class FloorPlan(
    val restaurantId: UUID,
    val areas: List<Area>,
    val tables: List<DiningTable>,
    val combinations: List<Combination>,
)
