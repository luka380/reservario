package com.reservario.restaurant.domain

import com.reservario.platform.core.error.DomainError
import java.util.UUID

enum class TableStatus { ACTIVE, OUT_OF_SERVICE, RETIRED }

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
    val status: String = "DRAFT",
    val version: Int = 0,
)

data class Area(
    val id: UUID,
    val name: String,
    val displayOrder: Int = 0,
    val indoor: Boolean = true,
    val smoking: Boolean = false,
    val status: LifecycleStatus = LifecycleStatus.ACTIVE,
)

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
    companion object {
        const val WHOLE_UNIT = "whole"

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
)

data class FloorPlan(
    val restaurantId: UUID,
    val areas: List<Area>,
    val tables: List<DiningTable>,
    val combinations: List<Combination>,
)
