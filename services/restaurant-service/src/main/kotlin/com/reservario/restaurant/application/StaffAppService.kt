package com.reservario.restaurant.application

import com.reservario.contracts.restaurant.v1.AssignmentChanged
import com.reservario.contracts.restaurant.v1.ShiftCancelled
import com.reservario.contracts.restaurant.v1.ShiftPublished
import com.reservario.contracts.restaurant.v1.StaffDeactivated
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.Assignment
import com.reservario.restaurant.domain.ServiceSection
import com.reservario.restaurant.domain.Shift
import com.reservario.restaurant.domain.StaffMember
import com.reservario.restaurant.domain.requireField
import com.reservario.restaurant.infrastructure.ConstraintViolations
import com.reservario.restaurant.infrastructure.FloorPlanRepository
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.RestaurantEvents
import com.reservario.restaurant.infrastructure.StaffRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class DayRoster(
    val date: LocalDate,
    val shifts: List<Shift>,
    val assignments: List<Assignment>,
    val sections: List<ServiceSection>,
)

@Service
class StaffAppService(
    private val staff: StaffRepository,
    private val floorPlan: FloorPlanRepository,
    private val permissions: PermissionEvaluator,
    private val events: RestaurantEvents,
    private val clock: Clock,
) {
    @Transactional
    fun upsertStaff(
        caller: AccessToken,
        restaurantId: UUID,
        member: StaffMember,
    ): StaffMember {
        permissions.require(caller, "staff:manage", restaurantId)
        member.validate()
        if (member.id.version() == 0) {
            return staff.requireStaff(restaurantId, staff.addStaff(restaurantId, member.copy(id = Uuid7.generate())))
        }
        if (!staff.updateStaff(restaurantId, member)) throw DomainError.NotFound("staff member", member.id.toString())
        return staff.requireStaff(restaurantId, member.id)
    }

    /**
     * Somebody stops working here.
     *
     * Their future shifts are cancelled so nobody counts on them, and identity-service takes
     * their roles at this restaurant away when it hears about it. What they did stays theirs.
     */
    @Transactional
    fun deactivate(
        caller: AccessToken,
        restaurantId: UUID,
        staffId: UUID,
    ) {
        permissions.require(caller, "staff:manage", restaurantId)
        val member = staff.requireStaff(restaurantId, staffId)
        if (!member.isActive) return
        staff.shiftsStartingAfter(staffId, Instant.now(clock)).forEach { cancel(restaurantId, it) }
        staff.deactivate(restaurantId, staffId)
        events.publish(
            "staff.deactivated",
            restaurantId,
            staffId,
            StaffDeactivated
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setUserId(ProtoMappers.uuid(member.userId))
                .setDisplayName(member.displayName)
                .build(),
        )
    }

    @Transactional(readOnly = true)
    fun list(
        caller: AccessToken,
        restaurantId: UUID,
        includeInactive: Boolean,
    ): List<StaffMember> {
        permissions.require(caller, "staff:read", restaurantId)
        return staff.staff(restaurantId, includeInactive)
    }

    @Transactional
    fun upsertSection(
        caller: AccessToken,
        restaurantId: UUID,
        section: ServiceSection,
    ): ServiceSection {
        permissions.require(caller, "assignment:manage", restaurantId)
        requireField(section.name.isNotBlank(), "name", "Ime reona je obavezno")
        val here = floorPlan.tables(restaurantId, includeRetired = false).map { it.id }.toSet()
        requireField(here.containsAll(section.tableIds), "tableIds", "Neki od stolova ne postoje u ovom restoranu")
        val id = if (section.id.version() == 0) Uuid7.generate() else section.id
        val saved = section.copy(id = id, tableIds = section.tableIds.distinct())
        ConstraintViolations.translating("ux_section_name", "Reon '${section.name}' već postoji") {
            staff.upsertSection(restaurantId, saved)
        }
        return saved
    }

    @Transactional
    fun retireSection(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) {
        permissions.require(caller, "assignment:manage", restaurantId)
        if (!staff.retireSection(restaurantId, id)) throw DomainError.NotFound("section", id.toString())
    }

    /**
     * Rosters a shift.
     *
     * The overlap check is the database's: two shifts for one person at the same time are
     * refused by an exclusion constraint, which is translated here into something a manager
     * can read rather than a stack trace.
     */
    @Transactional
    fun planShift(
        caller: AccessToken,
        restaurantId: UUID,
        staffId: UUID,
        businessDate: LocalDate,
        startsAt: Instant,
        endsAt: Instant,
        position: String,
    ): Shift {
        permissions.require(caller, "shift:manage", restaurantId)
        val member = staff.requireStaff(restaurantId, staffId)
        if (!member.isActive) throw DomainError.Conflict("${member.displayName} više ne radi ovde")
        val length = Duration.between(startsAt, endsAt)
        requireField(length > Duration.ZERO && length <= LONGEST_SHIFT, "endsAt", "Smena traje najviše ${LONGEST_SHIFT.toHours()} sati")
        val effectivePosition = position.ifBlank { member.position }
        StaffMember.requirePosition(effectivePosition)

        val shift =
            Shift(
                id = Uuid7.generate(),
                staffId = staffId,
                staffUserId = member.userId,
                staffDisplayName = member.displayName,
                businessDate = businessDate,
                startsAt = startsAt,
                endsAt = endsAt,
                position = effectivePosition,
            )
        ConstraintViolations.translating("ex_no_double_shift", "${member.displayName} već ima smenu u to vreme") {
            staff.insertShift(restaurantId, shift)
        }
        return shift
    }

    @Transactional
    fun publishShifts(
        caller: AccessToken,
        restaurantId: UUID,
        date: LocalDate,
    ): Int {
        permissions.require(caller, "shift:manage", restaurantId)
        val published = staff.publishShifts(restaurantId, date)
        if (published.isNotEmpty()) {
            events.publish(
                "shift.published",
                restaurantId,
                restaurantId,
                ShiftPublished
                    .newBuilder()
                    .setRestaurantId(ProtoMappers.uuid(restaurantId))
                    .setBusinessDate(ProtoMappers.date(date))
                    .addAllShifts(published.map(ProtoMappers::publishedShift))
                    .build(),
            )
        }
        return published.size
    }

    @Transactional
    fun cancelShift(
        caller: AccessToken,
        restaurantId: UUID,
        shiftId: UUID,
    ) {
        permissions.require(caller, "shift:manage", restaurantId)
        val shift = staff.requireShift(restaurantId, shiftId)
        if (shift.status != CANCELLED) cancel(restaurantId, shift)
    }

    private fun cancel(
        restaurantId: UUID,
        shift: Shift,
    ) {
        staff.cancelShift(shift.id)
        events.publish(
            "shift.cancelled",
            restaurantId,
            shift.id,
            ShiftCancelled
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setBusinessDate(ProtoMappers.date(shift.businessDate))
                .setShift(ProtoMappers.publishedShift(shift))
                .setWasPublished(shift.status == PUBLISHED)
                .build(),
        )
    }

    /** What the caller is down to work. Published shifts only: a plan may still change. */
    @Transactional(readOnly = true)
    fun myShifts(
        caller: AccessToken,
        restaurantId: UUID,
        from: LocalDate,
        to: LocalDate,
    ): List<Shift> {
        val me = staff.findByUser(restaurantId, caller.subject) ?: return emptyList()
        return staff.publishedShiftsOf(me.id, from, to)
    }

    /** Assigns a server to a table, an area or a named section for part of their shift. */
    @Transactional
    fun assignServer(
        caller: AccessToken,
        restaurantId: UUID,
        shiftId: UUID,
        scopeType: String,
        scopeId: UUID,
        from: Instant,
        to: Instant,
    ): Assignment {
        permissions.require(caller, "assignment:manage", restaurantId)
        val shift = staff.requireShift(restaurantId, shiftId)
        if (shift.status == CANCELLED) throw DomainError.Conflict("Smena je otkazana")
        requireField(to.isAfter(from), "to", "Zaduženje mora trajati duže od nula minuta")
        requireField(!from.isBefore(shift.startsAt) && !to.isAfter(shift.endsAt), "from", "Zaduženje mora biti u okviru smene")
        requireScope(restaurantId, scopeType, scopeId)

        val assignment = Assignment(Uuid7.generate(), shiftId, scopeType, scopeId, from, to)
        ConstraintViolations.translating("ex_one_server_per_scope", "Neko već pokriva to mesto u tom periodu") {
            staff.insertAssignment(restaurantId, assignment, caller.subject)
        }
        publishAssignment(restaurantId, assignment, shift.staffDisplayName, removed = false)
        return assignment
    }

    /** What is being covered has to be something of this restaurant's. */
    private fun requireScope(
        restaurantId: UUID,
        scopeType: String,
        scopeId: UUID,
    ) {
        val here =
            when (scopeType) {
                "TABLE" -> floorPlan.tables(restaurantId, includeRetired = false).map { it.id }
                "AREA" -> floorPlan.areas(restaurantId, includeRetired = false).map { it.id }
                "SECTION" -> staff.sections(restaurantId).map { it.id }
                else -> throw DomainError.Invalid("scopeType", "Opseg mora biti TABLE, AREA ili SECTION")
            }
        requireField(scopeId in here, "scopeId", "To što dodeljujete ne postoji u ovom restoranu")
    }

    @Transactional
    fun removeAssignment(
        caller: AccessToken,
        restaurantId: UUID,
        id: UUID,
    ) {
        permissions.require(caller, "assignment:manage", restaurantId)
        val removed = staff.cancelAssignment(restaurantId, id) ?: throw DomainError.NotFound("assignment", id.toString())
        val shift = staff.requireShift(restaurantId, removed.shiftId)
        publishAssignment(restaurantId, removed, shift.staffDisplayName, removed = true)
    }

    private fun publishAssignment(
        restaurantId: UUID,
        assignment: Assignment,
        staffName: String,
        removed: Boolean,
    ) = events.publish(
        "assignment.changed",
        restaurantId,
        assignment.id,
        AssignmentChanged
            .newBuilder()
            .setRestaurantId(ProtoMappers.uuid(restaurantId))
            .setShiftId(ProtoMappers.uuid(assignment.shiftId))
            .setStaffDisplayName(staffName)
            .setScopeType(assignment.scopeType)
            .setScopeId(ProtoMappers.uuid(assignment.scopeId))
            .setFrom(ProtoMappers.timestamp(assignment.from))
            .setTo(ProtoMappers.timestamp(assignment.to))
            .setRemoved(removed)
            .build(),
    )

    @Transactional(readOnly = true)
    fun roster(
        caller: AccessToken,
        restaurantId: UUID,
        date: LocalDate,
    ): DayRoster {
        permissions.require(caller, "staff:read", restaurantId)
        return DayRoster(
            date = date,
            shifts = staff.shifts(restaurantId, date),
            assignments = staff.assignments(restaurantId, date),
            sections = staff.sections(restaurantId),
        )
    }

    private companion object {
        const val PUBLISHED = "PUBLISHED"
        const val CANCELLED = "CANCELLED"
        val LONGEST_SHIFT: Duration = Duration.ofHours(16)
    }
}
