package com.reservario.ordering.infrastructure

import com.reservario.platform.core.outage.Breaker
import org.slf4j.LoggerFactory
import org.springframework.data.annotation.Id
import org.springframework.data.mongodb.core.MongoTemplate
import org.springframework.data.mongodb.core.mapping.Document
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID

/** The menu with its prices resolved, as every till and every guest page asks for it. */
@Document(collection = "menu_view")
data class MenuDocument(
    @Id val id: String,
    /** The revision of the menu it was made from. */
    val revision: Long,
    /** When a price list or a price next starts or stops, and this copy stops being right. */
    val validUntil: Instant,
    val generatedAt: Instant,
    val menu: MenuView,
)

/**
 * Keeps resolved menus in MongoDB, so reading one costs a lookup rather than the price-list join.
 *
 * A copy is never patched. It is right only for the revision it was made from and until the next
 * price boundary, and is made again when either has passed. If MongoDB is down the menu is
 * worked out from PostgreSQL each time, which is slower and just as correct.
 */
@Component
class MenuProjection(
    private val menus: MenuAdminRepository,
    private val prices: MenuRepository,
    private val houses: HouseReplica,
    private val mongo: MongoTemplate,
) {
    private val log = LoggerFactory.getLogger(javaClass)
    private val breaker = Breaker()

    fun current(
        restaurantId: UUID,
        header: MenuHeader,
        now: Instant,
    ): MenuView {
        // Read before the menu: a change in between makes this copy look older than it is,
        // which costs one rebuild, and never newer.
        val revision = menus.revision(restaurantId)
        val id = "$restaurantId:${header.id}"
        stored(id)?.let { if (it.revision == revision && now.isBefore(it.validUntil)) return it.menu }

        val menu = menus.view(restaurantId, header, now)
        store(MenuDocument(id, revision, validUntil(restaurantId, now), now, menu))
        return menu
    }

    private fun validUntil(
        restaurantId: UUID,
        now: Instant,
    ): Instant {
        val zone = houses.house(restaurantId).timezone
        val local = now.atZone(zone).toLocalDateTime()
        val boundary =
            prices.priceLists(restaurantId).minOfOrNull { it.nextBoundary(local) }
                ?: local.toLocalDate().plusDays(1).atStartOfDay()
        return listOfNotNull(boundary.atZone(zone).toInstant(), prices.nextPriceChange(restaurantId, now)).min()
    }

    private fun stored(id: String): MenuDocument? =
        breaker.ask(null, { log.warn("menu view could not be read; working it out instead", it) }) {
            mongo.findById(id, MenuDocument::class.java)
        }

    private fun store(document: MenuDocument) {
        breaker.ask(Unit, { log.warn("menu view could not be stored; the next read will work it out again", it) }) {
            mongo.save(document)
        }
    }
}
