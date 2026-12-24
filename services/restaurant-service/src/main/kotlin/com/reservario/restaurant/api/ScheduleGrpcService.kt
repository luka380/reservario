package com.reservario.restaurant.api

import com.google.protobuf.Empty
import com.reservario.contracts.restaurant.v1.DeleteRuleRequest
import com.reservario.contracts.restaurant.v1.EditTodayRequest
import com.reservario.contracts.restaurant.v1.GetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.GetTurnTimesRequest
import com.reservario.contracts.restaurant.v1.ListBusinessDaysRequest
import com.reservario.contracts.restaurant.v1.ListBusinessDaysResponse
import com.reservario.contracts.restaurant.v1.ListPlansRequest
import com.reservario.contracts.restaurant.v1.ListPlansResponse
import com.reservario.contracts.restaurant.v1.MaterializeRequest
import com.reservario.contracts.restaurant.v1.MaterializeResponse
import com.reservario.contracts.restaurant.v1.OverrideBusinessDayRequest
import com.reservario.contracts.restaurant.v1.PreviewDaysRequest
import com.reservario.contracts.restaurant.v1.PreviewDaysResponse
import com.reservario.contracts.restaurant.v1.ResetBusinessDayRequest
import com.reservario.contracts.restaurant.v1.ScheduleServiceGrpcKt
import com.reservario.contracts.restaurant.v1.SetTurnTimesRequest
import com.reservario.contracts.restaurant.v1.TurnTimes
import com.reservario.contracts.restaurant.v1.UpsertPlanRequest
import com.reservario.contracts.restaurant.v1.UpsertRuleRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.restaurant.application.DayPreview
import com.reservario.restaurant.application.ScheduleAppService
import com.reservario.restaurant.application.TodayEdit
import com.reservario.restaurant.domain.DayStatus
import com.reservario.restaurant.domain.PlanSpec
import com.reservario.restaurant.domain.Recurrence
import com.reservario.restaurant.domain.RuleSpec
import com.reservario.restaurant.domain.ScheduleChange
import com.reservario.restaurant.domain.SlotMode
import com.reservario.restaurant.domain.TurnTimeBand
import com.reservario.restaurant.domain.WindowSpec
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.ProtoMappers.toLocalDateOrNull
import com.reservario.restaurant.infrastructure.ProtoMappers.toUuidOrNull
import com.reservario.restaurant.infrastructure.TableExceptionRow
import org.springframework.stereotype.Component
import java.time.Instant
import java.time.LocalTime
import java.util.UUID
import com.reservario.contracts.restaurant.v1.BusinessDay as ProtoBusinessDay
import com.reservario.contracts.restaurant.v1.DayPreview as ProtoDayPreview
import com.reservario.contracts.restaurant.v1.SchedulePlan as ProtoSchedulePlan
import com.reservario.contracts.restaurant.v1.ScheduleRule as ProtoScheduleRule
import com.reservario.contracts.restaurant.v1.ServiceWindow as ProtoServiceWindow

@Component
class ScheduleGrpcService(
    private val schedule: ScheduleAppService,
    private val caller: CallerResolver,
) : ScheduleServiceGrpcKt.ScheduleServiceCoroutineImplBase() {
    override suspend fun listPlans(request: ListPlansRequest): ListPlansResponse =
        mapDomainErrors {
            val plans = schedule.plans(caller.require(), requireId(request.restaurantId.toUuidOrNull()))
            ListPlansResponse.newBuilder().addAllPlans(plans.map(::toProto)).build()
        }

    private fun toProto(plan: PlanSpec): ProtoSchedulePlan =
        ProtoSchedulePlan
            .newBuilder()
            .setId(ProtoMappers.uuid(plan.id))
            .setRestaurantId(ProtoMappers.uuid(plan.restaurantId))
            .setName(plan.name)
            .setPriority(plan.priority)
            .setStatus(plan.status)
            .apply {
                plan.activeFrom?.let { activeFrom = ProtoMappers.date(it) }
                plan.activeTo?.let { activeTo = ProtoMappers.date(it) }
            }.addAllRules(plan.rules.map(::toProto))
            .build()

    private fun toProto(rule: RuleSpec): ProtoScheduleRule =
        ProtoScheduleRule
            .newBuilder()
            .setId(ProtoMappers.uuid(rule.id))
            .setPlanId(ProtoMappers.uuid(rule.planId))
            .setRecurrence(rule.recurrence.name)
            .setPriority(rule.priority)
            .setIsClosed(rule.isClosed)
            .apply {
                rule.weekdayMask?.let { weekdayMask = it }
                rule.specificDate?.let { specificDate = ProtoMappers.date(it) }
                rule.rangeFrom?.let { rangeFrom = ProtoMappers.date(it) }
                rule.rangeTo?.let { rangeTo = ProtoMappers.date(it) }
                rule.note?.let { note = it }
            }.addAllWindows(
                rule.windows.map { window ->
                    ProtoServiceWindow
                        .newBuilder()
                        .setId(ProtoMappers.uuid(window.id))
                        .setName(window.name)
                        // Wall clock, as the manager typed it. The instants a day resolves to
                        // are a property of that day, not of the rule that produced it.
                        .setOpensAt(window.opensAt.toString())
                        .setClosesAt(window.closesAt.toString())
                        .setCrossesMidnight(window.crossesMidnight)
                        .setSlotMode(window.slotMode.name)
                        .setSlotIntervalMinutes(window.slotIntervalMinutes)
                        .setLastSeatingMinutesBeforeClose(window.lastSeatingMinutesBeforeClose)
                        .setMaxCoversPerInterval(window.maxCoversPerInterval ?: 0)
                        .setDisplayOrder(window.displayOrder)
                        .addAllAreaIds(window.areaIds.map(ProtoMappers::uuid))
                        .build()
                },
            ).build()

    override suspend fun upsertPlan(request: UpsertPlanRequest): ProtoSchedulePlan =
        mapDomainErrors { toProto(schedule.upsertPlan(caller.require(), toPlan(request))) }

    private fun toPlan(request: UpsertPlanRequest) =
        PlanSpec(
            id = request.id.toUuidOrNull() ?: Uuid7.generate(),
            restaurantId = requireId(request.restaurantId.toUuidOrNull()),
            name = request.name.trim(),
            priority = request.priority,
            activeFrom = request.activeFrom.toLocalDateOrNull(),
            activeTo = request.activeTo.toLocalDateOrNull(),
            status = request.status.ifBlank { "ACTIVE" },
        )

    override suspend fun upsertRule(request: UpsertRuleRequest): ProtoScheduleRule =
        mapDomainErrors {
            val rule = toRule(request)
            toProto(schedule.upsertRule(caller.require(), requireId(request.restaurantId.toUuidOrNull()), rule.planId, rule))
        }

    /** Only the dates its recurrence uses are kept, so changing a rule's kind leaves none behind. */
    private fun toRule(request: UpsertRuleRequest): RuleSpec {
        val recurrence =
            runCatching { Recurrence.valueOf(request.recurrence) }
                .getOrElse { throw DomainError.Invalid("recurrence", "Nepoznato ponavljanje: ${request.recurrence}") }
        return RuleSpec(
            id = request.id.toUuidOrNull() ?: Uuid7.generate(),
            planId = requireId(request.planId.toUuidOrNull()),
            planName = "",
            planPriority = 0,
            recurrence = recurrence,
            weekdayMask = request.weekdayMask.takeIf { recurrence == Recurrence.WEEKLY },
            specificDate = request.specificDate.toLocalDateOrNull().takeIf { recurrence == Recurrence.DATE },
            rangeFrom = request.rangeFrom.toLocalDateOrNull().takeIf { recurrence == Recurrence.DATE_RANGE },
            rangeTo = request.rangeTo.toLocalDateOrNull().takeIf { recurrence == Recurrence.DATE_RANGE },
            priority = request.priority,
            isClosed = request.isClosed,
            note = request.note.ifBlank { null },
            windows = if (request.isClosed) emptyList() else request.windowsList.map(::toWindowSpec),
        )
    }

    override suspend fun deleteRule(request: DeleteRuleRequest): Empty =
        mapDomainErrors {
            schedule.deleteRule(caller.require(), requireId(request.restaurantId.toUuidOrNull()), requireId(request.id.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun getTurnTimes(request: GetTurnTimesRequest): TurnTimes =
        mapDomainErrors {
            val bands = schedule.turnTimes(caller.require(), requireId(request.restaurantId.toUuidOrNull()))
            TurnTimes.newBuilder().addAllBands(bands.map(ProtoMappers::turnTimeBand)).build()
        }

    override suspend fun setTurnTimes(request: SetTurnTimesRequest): Empty =
        mapDomainErrors {
            schedule.setTurnTimes(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                request.bandsList.map { TurnTimeBand(it.minParty, it.maxParty, it.minutes) },
            )
            Empty.getDefaultInstance()
        }

    override suspend fun previewDays(request: PreviewDaysRequest): PreviewDaysResponse =
        mapDomainErrors {
            val previews =
                schedule.preview(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    if (request.days > 0) request.days else DEFAULT_HORIZON,
                    changeIn(request),
                )
            PreviewDaysResponse
                .newBuilder()
                .addAllDays(
                    previews.map(::toProto),
                ).setChangedCount(previews.count { it.changes && !it.protectedByHumanEdit })
                .setProtectedCount(previews.count { it.protectedByHumanEdit })
                .build()
        }

    private fun changeIn(request: PreviewDaysRequest): ScheduleChange? =
        when (request.changeCase) {
            // A preview is of one restaurant, whatever the plan in it says or leaves out.
            PreviewDaysRequest.ChangeCase.PLAN ->
                ScheduleChange.SavePlan(
                    toPlan(
                        request.plan
                            .toBuilder()
                            .setRestaurantId(request.restaurantId)
                            .build(),
                    ),
                )
            PreviewDaysRequest.ChangeCase.RULE -> ScheduleChange.SaveRule(toRule(request.rule))
            PreviewDaysRequest.ChangeCase.DELETED_RULE_ID ->
                ScheduleChange.DeleteRule(requireId(request.deletedRuleId.toUuidOrNull()))
            PreviewDaysRequest.ChangeCase.CHANGE_NOT_SET, null -> null
        }

    private fun toProto(day: DayPreview): ProtoDayPreview =
        ProtoDayPreview
            .newBuilder()
            .setDate(ProtoMappers.date(day.date))
            .setStatus(day.status.name)
            .setResolvedFrom(day.resolvedFrom)
            .addAllAlsoMatched(day.alsoMatched)
            .addAllWindows(day.windows.map(ProtoMappers::window))
            .setCurrentStatus(
                day.current
                    ?.status
                    ?.name
                    .orEmpty(),
            ).addAllCurrentWindows(
                day.current
                    ?.windows
                    .orEmpty()
                    .map(ProtoMappers::window),
            ).setChanges(day.changes)
            .setProtectedByHumanEdit(day.protectedByHumanEdit)
            .build()

    override suspend fun getBusinessDay(request: GetBusinessDayRequest): ProtoBusinessDay =
        mapDomainErrors {
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            ProtoMappers.businessDay(schedule.day(requireId(request.restaurantId.toUuidOrNull()), date))
        }

    override suspend fun listBusinessDays(request: ListBusinessDaysRequest): ListBusinessDaysResponse =
        mapDomainErrors {
            val from = request.from.toLocalDateOrNull() ?: throw DomainError.Invalid("from", "Obavezan")
            val to = request.to.toLocalDateOrNull() ?: throw DomainError.Invalid("to", "Obavezan")
            ListBusinessDaysResponse
                .newBuilder()
                .addAllDays(
                    schedule.days(requireId(request.restaurantId.toUuidOrNull()), from, to).map(ProtoMappers::businessDay),
                ).build()
        }

    override suspend fun overrideBusinessDay(request: OverrideBusinessDayRequest): ProtoBusinessDay =
        mapDomainErrors {
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            val saved =
                schedule.overrideDay(
                    caller = caller.require(),
                    restaurantId = requireId(request.restaurantId.toUuidOrNull()),
                    date = date,
                    status = statusOf(request.status),
                    note = request.note.ifBlank { null },
                    windows = request.windowsList.map(::toWindowSpec),
                )
            ProtoMappers.businessDay(saved)
        }

    override suspend fun resetBusinessDay(request: ResetBusinessDayRequest): ProtoBusinessDay =
        mapDomainErrors {
            val date = request.date.toLocalDateOrNull() ?: throw DomainError.Invalid("date", "Obavezan")
            ProtoMappers.businessDay(
                schedule.resetDay(caller.require(), requireId(request.restaurantId.toUuidOrNull()), date),
            )
        }

    override suspend fun editToday(request: EditTodayRequest): ProtoBusinessDay =
        mapDomainErrors {
            val edit =
                TodayEdit(
                    status = request.status.ifBlank { null }?.let(::statusOf),
                    keepNote = !request.hasNote(),
                    note = request.note.ifBlank { null },
                    windows = request.windowsList.map(::toWindowSpec),
                    exceptions =
                        request.exceptionsList.map {
                            TableExceptionRow(
                                tableId = requireId(it.tableId.toUuidOrNull()),
                                kind = it.kind.ifBlank { "CLOSED" },
                                effectiveFrom = if (it.hasEffectiveFrom()) Instant.ofEpochSecond(it.effectiveFrom.seconds) else null,
                                reason = it.reason.ifBlank { null },
                            )
                        },
                    clearedTableIds = request.clearedTableIdsList.mapNotNull { it.toUuidOrNull() },
                )
            ProtoMappers.businessDay(
                schedule.editToday(caller.require(), requireId(request.restaurantId.toUuidOrNull()), edit),
            )
        }

    override suspend fun materialize(request: MaterializeRequest): MaterializeResponse =
        mapDomainErrors {
            val result =
                schedule.materialize(
                    caller.require(),
                    requireId(request.restaurantId.toUuidOrNull()),
                    request.days.takeIf { it > 0 },
                )
            MaterializeResponse
                .newBuilder()
                .setCreated(result.created)
                .setUpdated(result.updated)
                .setSkippedHumanEdits(result.skippedHumanEdits)
                .build()
        }

    // ---- mapping -----------------------------------------------------------

    private fun toWindowSpec(window: ProtoServiceWindow): WindowSpec =
        WindowSpec(
            id = window.id.toUuidOrNull() ?: UUID(0, 0),
            name = window.name,
            opensAt = parseTime(window.opensAt, "opensAt"),
            closesAt = parseTime(window.closesAt, "closesAt"),
            crossesMidnight = window.crossesMidnight,
            slotMode =
                runCatching { SlotMode.valueOf(window.slotMode.ifBlank { "FIXED" }) }
                    .getOrElse { throw DomainError.Invalid("slotMode", "Nepoznat režim: ${window.slotMode}") },
            slotIntervalMinutes = if (window.slotIntervalMinutes > 0) window.slotIntervalMinutes else DEFAULT_INTERVAL,
            lastSeatingMinutesBeforeClose = window.lastSeatingMinutesBeforeClose,
            maxCoversPerInterval = window.maxCoversPerInterval.takeIf { it > 0 },
            displayOrder = window.displayOrder,
            areaIds = window.areaIdsList.mapNotNull { it.toUuidOrNull() },
        )

    private fun parseTime(
        raw: String,
        field: String,
    ): LocalTime =
        runCatching { LocalTime.parse(raw) }
            .getOrElse { throw DomainError.Invalid(field, "Vreme mora biti u obliku HH:mm, dobijeno '$raw'") }

    private fun statusOf(raw: String): DayStatus =
        runCatching { DayStatus.valueOf(raw) }
            .getOrElse { throw DomainError.Invalid("status", "Status mora biti OPEN ili CLOSED") }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")

    private companion object {
        const val DEFAULT_HORIZON = 60
        const val DEFAULT_INTERVAL = 30
    }
}
