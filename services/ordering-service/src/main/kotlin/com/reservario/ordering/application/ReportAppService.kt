package com.reservario.ordering.application

import com.reservario.ordering.domain.Money
import com.reservario.ordering.domain.requireField
import com.reservario.ordering.infrastructure.DayTakings
import com.reservario.ordering.infrastructure.HouseReplica
import com.reservario.ordering.infrastructure.ItemSales
import com.reservario.ordering.infrastructure.MethodTakings
import com.reservario.ordering.infrastructure.ReportPeriod
import com.reservario.ordering.infrastructure.ReportRepository
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.UUID

data class Takings(
    val currency: String,
    val days: List<DayTakings>,
    val methods: List<MethodTakings>,
    val bestSellers: List<ItemSales>,
)

/** What the house took, for whoever owns it. */
@Service
class ReportAppService(
    private val reports: ReportRepository,
    private val houses: HouseReplica,
    private val permissions: PermissionEvaluator,
) {
    @Transactional(readOnly = true)
    fun takings(
        caller: AccessToken,
        restaurantId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): Takings {
        permissions.require(caller, "report:view", restaurantId)
        requireField(!to.isBefore(from), "to", "Kraj je pre početka")
        requireField(ChronoUnit.DAYS.between(from, to) < MAX_DAYS, "to", "Izveštaj obuhvata najviše $MAX_DAYS dana")
        val house = houses.house(restaurantId)
        val period = ReportPeriod(from, to, house.timezone)
        val busy = reports.days(restaurantId, period).associateBy { it.date }
        return Takings(
            currency = house.currency,
            // A day nobody came is a day too, and a chart has to show it.
            days = from.datesUntil(to.plusDays(1)).map { busy[it] ?: DayTakings(it, 0, 0, Money.ZERO) }.toList(),
            methods = reports.methods(restaurantId, period),
            bestSellers = reports.bestSellers(restaurantId, period, BEST_SELLERS),
        )
    }

    private companion object {
        const val MAX_DAYS = 92
        const val BEST_SELLERS = 10
    }
}
