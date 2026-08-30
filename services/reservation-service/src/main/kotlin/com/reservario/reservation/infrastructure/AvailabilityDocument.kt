package com.reservario.reservation.infrastructure

import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.mapping.Document
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

/**
 * A whole bookable day in one document.
 *
 * Answering "what can four people book on the twelfth?" from the normalised schema means
 * joining schedule rules, windows, areas, tables, units, occupancy and turn times, once per
 * candidate time. This is that answer, precomputed: one read, no joins (ADR-0002).
 */
@Document(collection = "availability_day")
data class AvailabilityDay(
    @Id val id: String,
    val restaurantId: UUID,
    val date: LocalDate,
    val timezone: String,
    val open: Boolean,
    val generatedAt: Instant,
    val windows: List<WindowView> = emptyList(),
    val units: List<UnitView> = emptyList(),
    val combinations: List<CombinationView> = emptyList(),
    val turnTimeBands: List<BandView> = emptyList(),
) {
    companion object {
        fun idFor(
            restaurantId: UUID,
            date: LocalDate,
        ): String = "$restaurantId:$date"
    }
}

data class WindowView(
    val name: String,
    val opensAt: Instant,
    val closesAt: Instant,
    val lastSeatingAt: Instant,
    val slotMode: String,
    val slotIntervalMinutes: Int,
    val maxCoversPerInterval: Int?,
    val areaIds: List<UUID> = emptyList(),
)

data class BusyRange(
    val from: Instant,
    val to: Instant,
)

data class UnitView(
    val unitId: UUID,
    val tableId: UUID,
    val tableLabel: String,
    val unitLabel: String,
    val areaId: UUID?,
    val areaName: String,
    val seats: Int,
    val tableSeatsMin: Int,
    val combinable: Boolean,
    val busy: List<BusyRange> = emptyList(),
) {
    fun isFreeFor(
        from: Instant,
        to: Instant,
    ): Boolean = busy.none { it.from < to && from < it.to }
}

data class CombinationView(
    val id: UUID,
    val label: String,
    val unitIds: List<UUID>,
    val seatsMin: Int,
    val seatsMax: Int,
    val autoAssignable: Boolean,
)

data class BandView(
    val minParty: Int,
    val maxParty: Int,
    val minutes: Int,
)
