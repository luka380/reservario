package com.reservario.reservation.infrastructure

import com.reservario.platform.core.outage.Breaker
import org.slf4j.LoggerFactory
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import tools.jackson.databind.ObjectMapper
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Builds the day document from PostgreSQL and keeps the caches honest.
 *
 * The rebuild is deterministic and complete rather than incremental: a projection that can
 * only be nudged forward is a projection that can drift, and rebuilding one day costs a
 * handful of indexed queries.
 */
@Component
class AvailabilityProjector(
    private val jdbc: JdbcClient,
    private val replica: ReplicaRepository,
    private val mongo: MongoTemplate,
    private val redis: StringRedisTemplate,
    private val json: ObjectMapper,
    private val reservations: ReservationRepository,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val mongoBreaker = Breaker()
    private val redisBreaker = Breaker()

    /**
     * When a stored day last could not be dropped or replaced. Any made before that may be missing
     * what was booked meanwhile, and is not believed once the store is back.
     */
    private val lastMissed = AtomicReference(Instant.EPOCH)

    fun rebuild(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay? {
        val restaurant = replica.restaurant(restaurantId) ?: return null
        val day = replica.day(restaurantId, date)
        val zone = ZoneId.of(restaurant.timezone)
        val dayStart = date.atStartOfDay(zone).toInstant()
        val dayEnd =
            date
                .plusDays(1)
                .atStartOfDay(zone)
                .toInstant()
                .plus(Duration.ofHours(END_OF_NIGHT_HOURS))

        val document =
            AvailabilityDay(
                id = AvailabilityDay.idFor(restaurantId, date),
                restaurantId = restaurantId,
                date = date,
                timezone = restaurant.timezone,
                open = day?.status == "OPEN" && restaurant.status == "ACTIVE",
                generatedAt = Instant.now(),
                windows =
                    day?.windows.orEmpty().map {
                        WindowView(
                            name = it.name,
                            opensAt = it.opensAt,
                            closesAt = it.closesAt,
                            lastSeatingAt = it.lastSeatingAt,
                            slotMode = it.slotMode,
                            slotIntervalMinutes = it.slotIntervalMinutes,
                            maxCoversPerInterval = it.maxCoversPerInterval,
                            areaIds = it.areaIds,
                        )
                    },
                units = unitsWithBusyRanges(restaurantId, dayStart, dayEnd, day),
                combinations =
                    replica.combinations(restaurantId).map {
                        CombinationView(it.id, it.label, it.unitIds, it.seatsMin, it.seatsMax, it.autoAssignable)
                    },
                turnTimeBands = replica.turnTimeBands(restaurantId).map { BandView(it.minParty, it.maxParty, it.minutes) },
                arrivals = reservations.arrivals(restaurantId, dayStart, dayEnd).map { ArrivalView(it.at, it.covers) },
            )

        changeMongo { mongo.save(document) }
        cache(document)
        log.debug("rebuilt availability for {} on {}: {} units", restaurantId, date, document.units.size)
        return document
    }

    /**
     * The stored day, unless it is old enough to be suspect.
     *
     * Every change drops the document, so age should never matter. It is the bound on how long
     * a mistake lasts when something fails between a commit and the drop that follows it.
     */
    fun find(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay? =
        mongoBreaker
            .ask(null, { log.warn("stored availability could not be read; working it out", it) }) {
                mongo.findOne(
                    Query(Criteria.where("_id").`is`(AvailabilityDay.idFor(restaurantId, date))),
                    AvailabilityDay::class.java,
                )
            }?.takeIf { it.generatedAt.isAfter(Instant.now().minus(DOCUMENT_MAX_AGE)) && isBelievable(it) }

    /** Drops stored days, for the next search to rebuild. Cheap enough to do for a whole season. */
    fun forget(
        restaurantId: UUID,
        dates: List<LocalDate>,
    ) {
        if (dates.isEmpty()) return
        val ids = dates.map { AvailabilityDay.idFor(restaurantId, it) }
        changeMongo { mongo.remove(Query(Criteria.where("_id").`in`(ids)), AvailabilityDay::class.java) }
        changeRedis { redis.delete(dates.map { cacheKey(restaurantId, it) }) }
    }

    fun cached(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay? =
        redisBreaker
            .ask(null, { log.warn("availability cache read failed, falling through", it) }) {
                redis.opsForValue().get(cacheKey(restaurantId, date))?.let { json.readValue(it, AvailabilityDay::class.java) }
            }?.takeIf(::isBelievable)

    fun cache(document: AvailabilityDay) {
        changeRedis {
            redis.opsForValue().set(
                cacheKey(document.restaurantId, document.date),
                json.writeValueAsString(document),
                CACHE_TTL,
            )
        }
    }

    private fun isBelievable(document: AvailabilityDay): Boolean = document.generatedAt.isAfter(lastMissed.get())

    private fun changeMongo(change: () -> Unit) = change(mongoBreaker, "MongoDB", change)

    private fun changeRedis(change: () -> Unit) = change(redisBreaker, "Redis", change)

    private fun change(
        breaker: Breaker,
        store: String,
        change: () -> Unit,
    ) {
        val done =
            breaker.ask(false, { log.warn("{} is away; availability is worked out from the database", store, it) }) {
                change()
                true
            }
        if (!done) lastMissed.set(Instant.now())
    }

    /**
     * Drops the cached day.
     *
     * Called whenever a booking changes. A stale document could only ever offer a table that
     * has just gone, which the write path refuses — but offering it is still a worse
     * experience than not.
     */
    fun invalidate(
        restaurantId: UUID,
        date: LocalDate,
    ) {
        changeRedis { redis.delete(cacheKey(restaurantId, date)) }
    }

    private fun unitsWithBusyRanges(
        restaurantId: UUID,
        from: Instant,
        to: Instant,
        day: ReplicaDay?,
    ): List<UnitView> {
        val taken =
            jdbc
                .sql(
                    """
                    SELECT o.id, o.table_unit_id, u.table_id, u.status AS unit_status,
                           lower(o.period) AS busy_from, upper(o.period) AS busy_to,
                           o.kind, o.reservation_id, o.reason
                    FROM table_occupancy o
                    JOIN rep_table_unit u ON u.id = o.table_unit_id
                    WHERE o.restaurant_id = :restaurant AND o.state = 'ACTIVE'
                      AND o.period && tstzrange(:from, :to, '[)')
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("from", java.sql.Timestamp.from(from))
                .param("to", java.sql.Timestamp.from(to))
                .query { rs, _ ->
                    TakenUnit(
                        unitId = rs.getObject("table_unit_id", UUID::class.java),
                        tableId = rs.getObject("table_id", UUID::class.java),
                        pieceIsGone = rs.getString("unit_status") == "RETIRED",
                        range =
                            BusyRange(
                                from = rs.getTimestamp("busy_from").toInstant(),
                                to = rs.getTimestamp("busy_to").toInstant(),
                                kind = rs.getString("kind"),
                                occupancyId = rs.getObject("id", UUID::class.java),
                                reservationId = rs.getObject("reservation_id", UUID::class.java),
                                reason = rs.getString("reason"),
                            ),
                    )
                }.list()
        val byUnit = taken.groupBy({ it.unitId }, { it.range })
        // Booked as one piece and since divided, or the other way round: it takes the whole table.
        val byTable = taken.filter { it.pieceIsGone }.groupBy({ it.tableId }, { it.range })

        return replica
            .allUnits(restaurantId, day?.openedTables.orEmpty())
            .map {
                UnitView(
                    unitId = it.unitId,
                    tableId = it.tableId,
                    tableLabel = it.tableLabel,
                    unitLabel = it.unitLabel,
                    areaId = it.areaId,
                    areaName = it.areaName,
                    seats = it.seats,
                    tableSeatsMin = it.tableSeatsMin,
                    combinable = it.combinable,
                    busy =
                        byUnit[it.unitId].orEmpty() + byTable[it.tableId].orEmpty() +
                            closure(it.tableId, day?.closures.orEmpty(), from, to),
                )
            }
    }

    private data class TakenUnit(
        val unitId: UUID,
        val tableId: UUID,
        val pieceIsGone: Boolean,
        val range: BusyRange,
    )

    /** A closed table stays on the floor plan, shown as closed, rather than vanishing from it. */
    private fun closure(
        tableId: UUID,
        closures: Map<UUID, Instant?>,
        from: Instant,
        to: Instant,
    ): List<BusyRange> {
        if (tableId !in closures) return emptyList()
        val start = closures[tableId] ?: from
        return if (start.isBefore(to)) listOf(BusyRange(start, to, kind = "CLOSED")) else emptyList()
    }

    private fun cacheKey(
        restaurantId: UUID,
        date: LocalDate,
    ) = "avail:$restaurantId:$date"

    private companion object {
        val CACHE_TTL: Duration = Duration.ofSeconds(120)
        val DOCUMENT_MAX_AGE: Duration = Duration.ofMinutes(5)

        /** Service can run past midnight, so the day's window extends into the small hours. */
        const val END_OF_NIGHT_HOURS = 6L
    }
}
