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
) {
    val isActive: Boolean get() = status == "ACTIVE"

    fun validate() {
        requireField(displayName.isNotBlank() && displayName.length <= MAX_NAME, "displayName", "Ime je obavezno")
        requirePosition(position)
    }

    companion object {
        private const val MAX_NAME = 120
        private val POSITIONS = setOf("SERVER", "HOST", "BARTENDER", "MANAGER", "CHEF")

        fun requirePosition(position: String) = requireField(position in POSITIONS, "position", "Nepoznata pozicija: $position")
    }
}

data class ServiceSection(
    val id: UUID,
    val name: String,
    val color: String? = null,
    val tableIds: List<UUID> = emptyList(),
)

data class Shift(
    val id: UUID,
    val staffId: UUID,
    val staffUserId: UUID,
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
