package com.reservario.ordering.api

import com.reservario.contracts.ordering.v1.AddLinesRequest
import com.reservario.contracts.ordering.v1.CloseSessionRequest
import com.reservario.contracts.ordering.v1.FireCourseRequest
import com.reservario.contracts.ordering.v1.GetSessionRequest
import com.reservario.contracts.ordering.v1.ListOpenSessionsRequest
import com.reservario.contracts.ordering.v1.ListOpenSessionsResponse
import com.reservario.contracts.ordering.v1.MoveSessionRequest
import com.reservario.contracts.ordering.v1.OpenSessionRequest
import com.reservario.contracts.ordering.v1.OrderServiceGrpcKt
import com.reservario.contracts.ordering.v1.ServeLineRequest
import com.reservario.contracts.ordering.v1.UpdateLineRequest
import com.reservario.contracts.ordering.v1.VoidLineRequest
import com.reservario.ordering.api.OrderingProtos.toUuidOrNull
import com.reservario.ordering.application.BillingAppService
import com.reservario.ordering.application.NewLine
import com.reservario.ordering.application.OrderAppService
import com.reservario.ordering.infrastructure.SessionTable
import com.reservario.platform.core.error.DomainError
import com.reservario.platform.grpc.mapDomainErrors
import com.reservario.platform.security.PermissionEvaluator
import org.springframework.stereotype.Component
import java.math.BigDecimal
import java.util.UUID
import com.reservario.contracts.ordering.v1.TableSession as ProtoSession

@Component
class OrderGrpcService(
    private val orders: OrderAppService,
    private val billing: BillingAppService,
    private val permissions: PermissionEvaluator,
    private val caller: CallerResolver,
) : OrderServiceGrpcKt.OrderServiceCoroutineImplBase() {
    override suspend fun openSession(request: OpenSessionRequest): ProtoSession =
        mapDomainErrors {
            val restaurantId = requireId(request.restaurantId.toUuidOrNull())
            val actor = caller.require()
            permissions.require(actor, "reservation:seat", restaurantId)
            OrderingProtos.session(
                orders.open(
                    restaurantId = restaurantId,
                    reservationId = request.reservationId.toUuidOrNull(),
                    tables = tablesOf(request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() }, request.tableLabelsList),
                    guestCount = request.guestCount,
                    openedBy = actor.subject,
                ),
            )
        }

    override suspend fun getSession(request: GetSessionRequest): ProtoSession =
        mapDomainErrors {
            val session = orders.get(requireId(request.id.toUuidOrNull()))
            permissions.require(caller.require(), "order:create", session.restaurantId)
            OrderingProtos.session(session)
        }

    override suspend fun listOpenSessions(request: ListOpenSessionsRequest): ListOpenSessionsResponse =
        mapDomainErrors {
            val found = orders.openSessions(caller.require(), requireId(request.restaurantId.toUuidOrNull()))
            ListOpenSessionsResponse.newBuilder().addAllSessions(found.map(OrderingProtos::session)).build()
        }

    override suspend fun moveSession(request: MoveSessionRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(
                orders.move(
                    caller.require(),
                    requireId(request.id.toUuidOrNull()),
                    tablesOf(request.tableUnitIdsList.mapNotNull { it.toUuidOrNull() }, request.tableLabelsList),
                ),
            )
        }

    override suspend fun closeSession(request: CloseSessionRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(billing.closeSession(caller.require(), requireId(request.id.toUuidOrNull())))
        }

    override suspend fun addLines(request: AddLinesRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(
                orders.addLines(
                    caller.require(),
                    requireId(request.sessionId.toUuidOrNull()),
                    request.linesList.map { line ->
                        NewLine(
                            menuItemId = requireId(line.menuItemId.toUuidOrNull()),
                            quantity = decimal(line.quantity, "quantity"),
                            courseNo = line.courseNo,
                            note = line.note.ifBlank { null },
                            modifierOptionIds = line.modifierOptionIdsList.mapNotNull { it.toUuidOrNull() },
                        )
                    },
                ),
            )
        }

    override suspend fun updateLine(request: UpdateLineRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(
                orders.updateLine(
                    caller.require(),
                    requireId(request.sessionId.toUuidOrNull()),
                    requireId(request.lineId.toUuidOrNull()),
                    request.quantity.ifBlank { null }?.let { decimal(it, "quantity") },
                    request.note.ifBlank { null },
                ),
            )
        }

    override suspend fun voidLine(request: VoidLineRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(
                orders.voidLine(
                    caller.require(),
                    requireId(request.sessionId.toUuidOrNull()),
                    requireId(request.lineId.toUuidOrNull()),
                    request.reason,
                ),
            )
        }

    override suspend fun fireCourse(request: FireCourseRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(
                orders.fireCourse(caller.require(), requireId(request.sessionId.toUuidOrNull()), request.courseNo),
            )
        }

    override suspend fun serveLine(request: ServeLineRequest): ProtoSession =
        mapDomainErrors {
            OrderingProtos.session(
                orders.serveLine(
                    caller.require(),
                    requireId(request.sessionId.toUuidOrNull()),
                    requireId(request.lineId.toUuidOrNull()),
                ),
            )
        }

    private fun tablesOf(
        unitIds: List<UUID>,
        labels: List<String>,
    ): List<SessionTable> = unitIds.mapIndexed { index, id -> SessionTable(id, labels.getOrElse(index) { "?" }) }

    private fun decimal(
        raw: String,
        field: String,
    ): BigDecimal =
        runCatching { BigDecimal(raw) }
            .getOrElse { throw DomainError.Invalid(field, "Neispravan broj: '$raw'") }

    private fun requireId(value: UUID?): UUID = value ?: throw DomainError.Invalid("id", "Obavezan")
}
