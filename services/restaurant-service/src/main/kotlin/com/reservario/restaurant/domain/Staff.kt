package com.reservario.restaurant.domain

import java.time.Instant
import java.time.LocalDate
import java.util.UUID

data class StaffMember(
    val id: UUID,
    val userId: UUID,
    val displayName: String,
    val position: String,
    val status: String = "ACTIVE",
)

data class ServiceSection(
    val id: UUID,
    val name: String,
    val color: String? = null,
    val tableIds: List<UUID> = emptyList(),
)

data class Shift(
    val id: UUID,
    val staffId: UUID,
    val staffDisplayName: String,
    val businessDate: LocalDate,
    val startsAt: Instant,
    val endsAt: Instant,
    val position: String,
    val status: String = "PLANNED",
)

data class Assignment(
    val id: UUID,
    val shiftId: UUID,
    val scopeType: String,
    val scopeId: UUID,
    val from: Instant,
    val to: Instant,
)
