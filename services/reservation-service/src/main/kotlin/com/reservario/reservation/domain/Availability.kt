package com.reservario.reservation.domain

import java.util.UUID

/** A unit that could take a booking, with everything the offer builder needs to judge it. */
data class BookableUnit(
    val unitId: UUID,
    val tableId: UUID,
    val tableLabel: String,
    val unitLabel: String,
    val areaId: UUID?,
    val areaName: String,
    val seats: Int,
    val tableSeatsMin: Int,
    val combinable: Boolean,
)

/** A pre-approved merge: two four-tops pushed together seat more than four plus four. */
data class BookableCombination(
    val id: UUID,
    val label: String,
    val unitIds: List<UUID>,
    val seatsMin: Int,
    val seatsMax: Int,
    val autoAssignable: Boolean,
)

data class Offer(
    val unitIds: List<UUID>,
    val label: String,
    val seats: Int,
    val areaName: String,
    val requiresMerge: Boolean,
)

/**
 * Chooses what to offer a party of a given size.
 *
 * The ordering is the interesting part. A single table always beats a merge, because moving
 * two tables together costs the restaurant work; among singles the smallest that fits wins,
 * so a couple does not take the eight-top that the party of eight will need at half past
 * eight. A preferred area floats to the top without excluding anything else, because an
 * offer in the wrong room still beats no table at all.
 */
object OfferBuilder {
    fun offersFor(
        partySize: Int,
        units: List<BookableUnit>,
        combinations: List<BookableCombination>,
        preferredAreaId: UUID? = null,
        limit: Int = DEFAULT_LIMIT,
    ): List<Offer> {
        val available = units.associateBy { it.unitId }

        val singles =
            units
                .filter { it.seats >= partySize && it.tableSeatsMin <= partySize }
                .sortedWith(compareBy({ it.seats }, { it.tableLabel }))
                .map {
                    Offer(
                        unitIds = listOf(it.unitId),
                        label = it.label(),
                        seats = it.seats,
                        areaName = it.areaName,
                        requiresMerge = false,
                    )
                }

        val merges =
            combinations
                .filter { it.autoAssignable && partySize in it.seatsMin..it.seatsMax }
                .filter { combination -> combination.unitIds.all { it in available } }
                .sortedWith(compareBy({ it.seatsMax }, { it.label }))
                .map { combination ->
                    Offer(
                        unitIds = combination.unitIds,
                        label = combination.label,
                        seats = combination.seatsMax,
                        areaName = combination.unitIds.firstNotNullOfOrNull { available[it]?.areaName }.orEmpty(),
                        requiresMerge = true,
                    )
                }

        // sortedByDescending is stable, so singles stay ahead of merges within each group.
        val ordered =
            if (preferredAreaId == null) {
                singles + merges
            } else {
                (singles + merges).sortedByDescending { matchesArea(it, available, preferredAreaId) }
            }
        return ordered.take(limit)
    }

    private fun matchesArea(
        offer: Offer,
        units: Map<UUID, BookableUnit>,
        preferredAreaId: UUID,
    ): Boolean = offer.unitIds.any { units[it]?.areaId == preferredAreaId }

    /** 'T12' when the table is whole, 'T20/A' when it has been divided. */
    private fun BookableUnit.label(): String = if (unitLabel == WHOLE) tableLabel else "$tableLabel/$unitLabel"

    private const val WHOLE = "whole"
    private const val DEFAULT_LIMIT = 20
}

/** How long a party of a given size holds a table. */
object TurnTime {
    const val DEFAULT_MINUTES = 90

    data class Band(
        val minParty: Int,
        val maxParty: Int,
        val minutes: Int,
    )

    fun forParty(
        partySize: Int,
        bands: List<Band>,
    ): Int {
        bands.firstOrNull { partySize in it.minParty..it.maxParty }?.let { return it.minutes }
        // A party larger than every configured band gets the widest band's time rather than
        // the default, because the bands exist precisely to say that bigger parties sit longer.
        return bands.maxByOrNull { it.maxParty }?.takeIf { partySize > it.maxParty }?.minutes ?: DEFAULT_MINUTES
    }
}
