package com.reservario.reservation.infrastructure

import com.fasterxml.jackson.databind.ObjectMapper
import org.slf4j.LoggerFactory
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.query.Criteria
import org.springframework.data.mongodb.core.query.Query
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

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
) {
    private val log = LoggerFactory.getLogger(javaClass)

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
                open = day?.status == "OPEN",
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
                units = unitsWithBusyRanges(restaurantId, dayStart, dayEnd, day?.closedTableIds.orEmpty()),
                combinations =
                    replica.combinations(restaurantId).map {
                        CombinationView(it.id, it.label, it.unitIds, it.seatsMin, it.seatsMax, it.autoAssignable)
                    },
                turnTimeBands = replica.turnTimeBands(restaurantId).map { BandView(it.minParty, it.maxParty, it.minutes) },
            )

        mongo.save(document)
        cache(document)
        log.debug("rebuilt availability for {} on {}: {} units", restaurantId, date, document.units.size)
        return document
    }

    fun find(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay? =
        mongo.findOne(
            Query(Criteria.where("_id").`is`(AvailabilityDay.idFor(restaurantId, date))),
            AvailabilityDay::class.java,
        )

    fun cached(
        restaurantId: UUID,
        date: LocalDate,
    ): AvailabilityDay? =
        runCatching {
            redis.opsForValue().get(cacheKey(restaurantId, date))?.let { json.readValue(it, AvailabilityDay::class.java) }
        }.onFailure { log.warn("availability cache read failed, falling through", it) }
            .getOrNull()

    fun cache(document: AvailabilityDay) {
        runCatching {
            redis.opsForValue().set(
                cacheKey(document.restaurantId, document.date),
                json.writeValueAsString(document),
                CACHE_TTL,
            )
        }.onFailure { log.warn("availability cache write failed; reads will fall through to Mongo", it) }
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
        runCatching { redis.delete(cacheKey(restaurantId, date)) }
            .onFailure { log.warn("availability cache invalidation failed for {} {}", restaurantId, date, it) }
    }

    private fun unitsWithBusyRanges(
        restaurantId: UUID,
        from: Instant,
        to: Instant,
        closedTableIds: Set<UUID>,
    ): List<UnitView> {
        val busy =
            jdbc
                .sql(
                    """
                    SELECT table_unit_id, lower(period) AS busy_from, upper(period) AS busy_to
                    FROM table_occupancy
                    WHERE restaurant_id = :restaurant AND state = 'ACTIVE'
                      AND period && tstzrange(:from, :to, '[)')
                    """.trimIndent(),
                ).param("restaurant", restaurantId)
                .param("from", java.sql.Timestamp.from(from))
                .param("to", java.sql.Timestamp.from(to))
                .query { rs, _ ->
                    rs.getObject("table_unit_id", UUID::class.java) to
                        BusyRange(rs.getTimestamp("busy_from").toInstant(), rs.getTimestamp("busy_to").toInstant())
                }.list()
                .groupBy({ it.first }, { it.second })

        return replica
            .allUnits(restaurantId)
            .filterNot { it.tableId in closedTableIds }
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
                    busy = busy[it.unitId].orEmpty(),
                )
            }
    }

    private fun cacheKey(
        restaurantId: UUID,
        date: LocalDate,
    ) = "avail:$restaurantId:$date"

    private companion object {
        val CACHE_TTL: Duration = Duration.ofSeconds(120)

        /** Service can run past midnight, so the day's window extends into the small hours. */
        const val END_OF_NIGHT_HOURS = 6L
    }
}
