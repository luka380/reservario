package com.reservario.restaurant.api

import com.google.protobuf.Empty
import com.reservario.contracts.restaurant.v1.AssignServerRequest
import com.reservario.contracts.restaurant.v1.CancelShiftRequest
import com.reservario.contracts.restaurant.v1.DeactivateStaffRequest
import com.reservario.contracts.restaurant.v1.GetDayRosterRequest
import com.reservario.contracts.restaurant.v1.ListMyShiftsRequest
import com.reservario.contracts.restaurant.v1.ListMyShiftsResponse
import com.reservario.contracts.restaurant.v1.ListStaffRequest
import com.reservario.contracts.restaurant.v1.ListStaffResponse
import com.reservario.contracts.restaurant.v1.PlanShiftRequest
import com.reservario.contracts.restaurant.v1.PublishShiftsRequest
import com.reservario.contracts.restaurant.v1.RemoveAssignmentRequest
import com.reservario.contracts.restaurant.v1.RetireSectionRequest
import com.reservario.contracts.restaurant.v1.StaffServiceGrpcKt
import com.reservario.contracts.restaurant.v1.UpsertSectionRequest
import com.reservario.contracts.restaurant.v1.UpsertStaffRequest
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.restaurant.application.StaffAppService
import com.reservario.restaurant.domain.Assignment
import com.reservario.restaurant.domain.ServiceSection
import com.reservario.restaurant.domain.Shift
import com.reservario.restaurant.domain.StaffMember
import com.reservario.restaurant.infrastructure.ProtoMappers
import com.reservario.restaurant.infrastructure.ProtoMappers.toLocalDateOrNull
import com.reservario.restaurant.infrastructure.ProtoMappers.toUuidOrNull
import org.springframework.stereotype.Component
import java.time.Instant
import java.util.UUID
import com.reservario.contracts.restaurant.v1.Assignment as ProtoAssignment
import com.reservario.contracts.restaurant.v1.DayRoster as ProtoDayRoster
import com.reservario.contracts.restaurant.v1.ServiceSection as ProtoSection
import com.reservario.contracts.restaurant.v1.Shift as ProtoShift
import com.reservario.contracts.restaurant.v1.StaffMember as ProtoStaffMember

@Component
class StaffGrpcService(
    private val staff: StaffAppService,
    private val caller: CallerResolver,
) : StaffServiceGrpcKt.StaffServiceCoroutineImplBase() {
    override suspend fun listStaff(request: ListStaffRequest): ListStaffResponse =
        mapDomainErrors {
            val found = staff.list(caller.require(), requireId(request.restaurantId.toUuidOrNull()), request.includeInactive)
            ListStaffResponse.newBuilder().addAllStaff(found.map(::toProto)).build()
        }

    override suspend fun upsertStaff(request: UpsertStaffRequest): ProtoStaffMember =
        mapDomainErrors {
            val member =
                StaffMember(
                    id = request.id.toUuidOrNull() ?: UUID(0, 0),
                    userId = requireId(request.userId.toUuidOrNull()),
                    displayName = request.displayName.trim(),
                    position = request.position.ifBlank { "SERVER" },
                )
            toProto(staff.upsertStaff(caller.require(), requireId(request.restaurantId.toUuidOrNull()), member))
        }

    override suspend fun deactivateStaff(request: DeactivateStaffRequest): Empty =
        mapDomainErrors {
            staff.deactivate(caller.require(), requireId(request.restaurantId.toUuidOrNull()), requireId(request.id.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun upsertSection(request: UpsertSectionRequest): ProtoSection =
        mapDomainErrors {
            val section =
                ServiceSection(
                    id = request.id.toUuidOrNull() ?: UUID(0, 0),
                    name = request.name,
                    color = request.color.ifBlank { null },
                    tableIds = request.tableIdsList.mapNotNull { it.toUuidOrNull() },
                )
            toProto(staff.upsertSection(caller.require(), requireId(request.restaurantId.toUuidOrNull()), section))
        }

    override suspend fun retireSection(request: RetireSectionRequest): Empty =
        mapDomainErrors {
            staff.retireSection(caller.require(), requireId(request.restaurantId.toUuidOrNull()), requireId(request.id.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun removeAssignment(request: RemoveAssignmentRequest): Empty =
        mapDomainErrors {
            staff.removeAssignment(
                caller.require(),
                requireId(request.restaurantId.toUuidOrNull()),
                requireId(request.id.toUuidOrNull()),
            )
            Empty.getDefaultInstance()
        }

    override suspend fun listMyShifts(request: ListMyShiftsRequest): ListMyShiftsResponse =
        mapDomainErrors {
            val from = request.from.toLocalDateOrNull() ?: throw DomainError.Invalid("from", "Obavezan")
            val to = request.to.toLocalDateOrNull() ?: throw DomainError.Invalid("to", "Obavezan")
            val shifts = staff.myShifts(caller.require(), requireId(request.restaurantId.toUuidOrNull()), from, to)
            ListMyShiftsResponse.newBuilder().addAllShifts(shifts.map(::toProto)).build()
        }

    override suspend fun planShift(request: PlanShiftRequest): ProtoShift =
        mapDomainErrors {
            val date = request.businessDate.toLocalDateOrNull() ?: throw DomainError.Invalid("businessDate", "Obavezan")
            toProto(
                staff.planShift(
                    caller = caller.require(),
                    restaurantId = requireId(request.restaurantId.toUuidOrNull()),
                    staffId = requireId(request.staffId.toUuidOrNull()),
                    businessDate = date,
                    startsAt = Instant.ofEpochSecond(request.startsAt.seconds),
                    endsAt = Instant.ofEpochSecond(request.endsAt.seconds),
                    position = request.position,
                ),
            )
        }

    override suspend fun publishShifts(request: PublishShiftsRequest): Empty =
        mapDomainErrors {
            val date = request.businessDate.toLocalDateOrNull() ?: throw DomainError.Invalid("businessDate", "Obavezan")
            staff.publishShifts(caller.require(), requireId(request.restaurantId.toUuidOrNull()), date)
            Empty.getDefaultInstance()
        }

    override suspend fun cancelShift(request: CancelShiftRequest): Empty =
        mapDomainErrors {
            staff.cancelShift(caller.require(), requireId(request.restaurantId.toUuidOrNull()), requireId(request.shiftId.toUuidOrNull()))
            Empty.getDefaultInstance()
        }

    override suspend fun assignServer(request: AssignServerRequest): ProtoAssignment =
        mapDomainErrors {
            toProto(
                staff.assignServer(
                    caller = caller.require(),
                    restaurantId = requireId(request.restaurantId.toUuidOrNull()),
                    shiftId = requireId(request.shiftId.toUuidOrNull()),
                    scopeType = request.scopeType,
                    scopeId = requireId(request.scopeId.toUuidOrNull()),
                    from = Instant.ofEpochSecond(request.from.seconds),
                    to = Instant.ofEpochSecond(request.to.seconds),
                ),
            )
        }

    override suspend fun getDayRoster(request: GetDayRosterRequest): ProtoDayRoster =
        mapDomainErrors {
            val date = request.businessDate.toLocalDateOrNull() ?: throw DomainError.Invalid("businessDate", "Obavezan")
            val roster = staff.roster(caller.require(), requireId(request.restaurantId.toUuidOrNull()), date)
            ProtoDayRoster
                .newBuilder()
                .setBusinessDate(ProtoMappers.date(roster.date))
                .addAllShifts(roster.shifts.map(::toProto))
                .addAllAssignments(roster.assignments.map(::toProto))
                .addAllSections(roster.sections.map(::toProto))
                .build()
        }

    private fun toProto(member: StaffMember): ProtoStaffMember =
        ProtoStaffMember
            .newBuilder()
            .setId(ProtoMappers.uuid(member.id))
            .setUserId(ProtoMappers.uuid(member.userId))
            .setDisplayName(member.displayName)
            .setPosition(member.position)
            .setStatus(member.status)
            .build()

    private fun toProto(section: ServiceSection): ProtoSection =
        ProtoSection
            .newBuilder()
            .setId(ProtoMappers.uuid(section.id))
            .setName(section.name)
            .setColor(section.color.orEmpty())
            .addAllTableIds(section.tableIds.map(ProtoMappers::uuid))
            .build()

    private fun toProto(shift: Shift): ProtoShift =
        ProtoShift
            .newBuilder()
            .setId(ProtoMappers.uuid(shift.id))
            .setStaffId(ProtoMappers.uuid(shift.staffId))
            .setStaffDisplayName(shift.staffDisplayName)
            .setBusinessDate(ProtoMappers.date(shift.businessDate))
            .setStartsAt(ProtoMappers.timestamp(shift.startsAt))
            .setEndsAt(ProtoMappers.timestamp(shift.endsAt))
            .setPosition(shift.position)
            .setStatus(shift.status)
            .build()

    private fun toProto(assignment: Assignment): ProtoAssignment =
        ProtoAssignment
            .newBuilder()
            .setId(ProtoMappers.uuid(assignment.id))
            .setShiftId(ProtoMappers.uuid(assignment.shiftId))
            .setScopeType(assignment.scopeType)
            .setScopeId(ProtoMappers.uuid(assignment.scopeId))
            .setFrom(ProtoMappers.timestamp(assignment.from))
            .setTo(ProtoMappers.timestamp(assignment.to))
            .build()

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")
}
