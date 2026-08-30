package com.reservario.restaurant.application

import com.reservario.contracts.restaurant.v1.AssignmentChanged
import com.reservario.contracts.restaurant.v1.ShiftPublished
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.core.id.Uuid7
import com.reservario.platform.security.AccessToken
import com.reservario.platform.security.PermissionEvaluator
import com.reservario.restaurant.domain.Assignment
import com.reservario.restaurant.domain.ServiceSection
import com.reservario.restaurant.domain.Shift
import com.reservario.restaurant.domain.StaffMember
import com.reservario.restaurant.infrastructure.ConstraintViolations
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.RestaurantEvents
import com.reservario.restaurant.infrastructure.StaffRepository
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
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
    private val permissions: PermissionEvaluator,
    private val events: RestaurantEvents,
) {
    @Transactional
    fun upsertStaff(
        caller: AccessToken,
        restaurantId: UUID,
        member: StaffMember,
    ): StaffMember {
        permissions.require(caller, "staff:manage", restaurantId)
        val saved = if (member.id.version() == 0) member.copy(id = Uuid7.generate()) else member
        staff.upsertStaff(restaurantId, saved)
        return saved
    }

    @Transactional
    fun deactivate(
        caller: AccessToken,
        restaurantId: UUID,
        staffId: UUID,
    ) {
        permissions.require(caller, "staff:manage", restaurantId)
        staff.deactivate(restaurantId, staffId)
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
        val saved = if (section.id.version() == 0) section.copy(id = Uuid7.generate()) else section
        staff.upsertSection(restaurantId, saved)
        return saved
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
        if (!endsAt.isAfter(startsAt)) {
            throw DomainError.Invalid("endsAt", "Smena mora trajati duže od nula minuta")
        }

        val shift =
            Shift(
                id = Uuid7.generate(),
                staffId = staffId,
                staffDisplayName = member.displayName,
                businessDate = businessDate,
                startsAt = startsAt,
                endsAt = endsAt,
                position = position.ifBlank { member.position },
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
        if (published > 0) {
            events.publish(
                "shift.published",
                restaurantId,
                restaurantId,
                ShiftPublished
                    .newBuilder()
                    .setRestaurantId(ProtoMappers.uuid(restaurantId))
                    .setBusinessDate(ProtoMappers.date(date))
                    .build(),
            )
        }
        return published
    }

    @Transactional
    fun cancelShift(
        caller: AccessToken,
        restaurantId: UUID,
        shiftId: UUID,
    ) {
        permissions.require(caller, "shift:manage", restaurantId)
        staff.cancelShift(restaurantId, shiftId)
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
        if (scopeType !in SCOPES) {
            throw DomainError.Invalid("scopeType", "Opseg mora biti TABLE, AREA ili SECTION")
        }
        val staffId = staff.requireShift(restaurantId, shiftId)
        if (!to.isAfter(from)) {
            throw DomainError.Invalid("to", "Zaduženje mora trajati duže od nula minuta")
        }

        val assignment = Assignment(Uuid7.generate(), shiftId, scopeType, scopeId, from, to)
        ConstraintViolations.translating("ex_one_server_per_scope", "Neko već pokriva to mesto u tom periodu") {
            staff.insertAssignment(restaurantId, assignment, caller.subject)
        }
        events.publish(
            "assignment.changed",
            restaurantId,
            assignment.id,
            AssignmentChanged
                .newBuilder()
                .setRestaurantId(ProtoMappers.uuid(restaurantId))
                .setShiftId(ProtoMappers.uuid(shiftId))
                .setStaffDisplayName(staff.requireStaff(restaurantId, staffId).displayName)
                .setScopeType(scopeType)
                .setScopeId(ProtoMappers.uuid(scopeId))
                .setFrom(ProtoMappers.timestamp(from))
                .setTo(ProtoMappers.timestamp(to))
                .build(),
        )
        return assignment
    }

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
        val SCOPES = setOf("TABLE", "AREA", "SECTION")
    }
}
