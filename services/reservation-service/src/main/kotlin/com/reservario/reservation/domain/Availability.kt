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
 * Chooses what to offer a party.
 *
 * A single table comes before joined ones, which cost the staff work, and the smallest that fits
 * before a larger one, which a larger party may still need. A preferred area goes first but excludes
 * nothing.
 *
 * Guests are offered only the joins a manager approved. Staff, who can see the room, may use the
 * others too, and any tables that can stand together when nothing else is big enough.
 */
object OfferBuilder {
    fun offersFor(
        partySize: Int,
        units: List<BookableUnit>,
        combinations: List<BookableCombination>,
        preferredAreaId: UUID? = null,
        limit: Int = DEFAULT_LIMIT,
        forStaff: Boolean = false,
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
                .filter { (it.autoAssignable || forStaff) && partySize in it.seatsMin..it.seatsMax }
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

        val approved = singles + merges
        val offers = if (approved.isEmpty() && forStaff) joined(partySize, units) else approved
        // sortedByDescending is stable, so singles stay ahead of merges within each group.
        val ordered =
            if (preferredAreaId == null) {
                offers
            } else {
                offers.sortedByDescending { matchesArea(it, available, preferredAreaId) }
            }
        return ordered.take(limit)
    }

    /** The fewest tables of one area that hold the party, and of those the smallest. */
    private fun joined(
        partySize: Int,
        units: List<BookableUnit>,
    ): List<Offer> =
        units
            .filter { it.combinable }
            .groupBy { it.areaId }
            .values
            .mapNotNull { area ->
                val largestFirst = area.sortedByDescending { it.seats }
                val count = (2..minOf(MOST_JOINED, area.size)).firstOrNull { n -> largestFirst.take(n).sumOf { it.seats } >= partySize }
                count?.let { trimmed(partySize, largestFirst, it) }
            }.sortedWith(compareBy({ it.size }, { group -> group.sumOf { it.seats } }))
            .map { group ->
                Offer(
                    unitIds = group.map { it.unitId },
                    label = group.map { it.label() }.sorted().joinToString("+"),
                    seats = group.sumOf { it.seats },
                    areaName = group.first().areaName,
                    requiresMerge = true,
                )
            }

    /** Takes [count] tables, each no larger than what the party still needs. */
    private fun trimmed(
        partySize: Int,
        largestFirst: List<BookableUnit>,
        count: Int,
    ): List<BookableUnit> {
        val chosen = mutableListOf<BookableUnit>()
        val left = largestFirst.toMutableList()
        repeat(count) { index ->
            val stillToCome = count - index - 1
            val needed = partySize - chosen.sumOf { it.seats }
            // The smallest that leaves the rest able to seat everybody else.
            val next = left.last { unit -> unit.seats + (left - unit).take(stillToCome).sumOf { it.seats } >= needed }
            chosen += next
            left -= next
        }
        return chosen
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
    private const val MOST_JOINED = 6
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
