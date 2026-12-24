package com.reservario.restaurant.infrastructure

import com.google.protobuf.Timestamp
import com.reservario.contracts.restaurant.v1.PublishedShift
import com.reservario.platform.grpc.WireValues
import com.reservario.restaurant.domain.Area
import com.reservario.restaurant.domain.Combination
import com.reservario.restaurant.domain.DiningTable
import com.reservario.restaurant.domain.ResolvedWindow
import com.reservario.restaurant.domain.Restaurant
import com.reservario.restaurant.domain.Shift
import com.reservario.restaurant.domain.TableUnit
import com.reservario.restaurant.domain.TurnTimeBand
import com.reservario.restaurant.infrastructure.ProtoMappers.toLocalDateOrNull
import com.reservario.restaurant.infrastructure.ProtoMappers.toUuidOrNull
import java.time.Instant
import java.time.LocalDate
import java.util.UUID
import com.reservario.contracts.common.v1.BusinessDate as ProtoDate
import com.reservario.contracts.common.v1.Uuid as ProtoUuid
import com.reservario.contracts.restaurant.v1.Area as ProtoArea
import com.reservario.contracts.restaurant.v1.BusinessDay as ProtoBusinessDay
import com.reservario.contracts.restaurant.v1.BusinessDayWindow as ProtoBusinessDayWindow
import com.reservario.contracts.restaurant.v1.Combination as ProtoCombination
import com.reservario.contracts.restaurant.v1.Photo as ProtoPhoto
import com.reservario.contracts.restaurant.v1.Restaurant as ProtoRestaurant
import com.reservario.contracts.restaurant.v1.Table as ProtoTable
import com.reservario.contracts.restaurant.v1.TableException as ProtoTableException
import com.reservario.contracts.restaurant.v1.TableUnit as ProtoTableUnit
import com.reservario.contracts.restaurant.v1.TurnTimeBand as ProtoTurnTimeBand

/** One place where domain types become wire types, shared by the API and the event publisher. */
object ProtoMappers {
    fun uuid(value: UUID): ProtoUuid = ProtoUuid.newBuilder().setValue(value.toString()).build()

    fun uuidOrNull(value: UUID?): ProtoUuid = value?.let(::uuid) ?: ProtoUuid.getDefaultInstance()

    fun ProtoUuid.toUuidOrNull(): UUID? = WireValues.uuidOrNull(value)

    fun date(value: LocalDate): ProtoDate =
        ProtoDate
            .newBuilder()
            .setYear(value.year)
            .setMonth(value.monthValue)
            .setDay(value.dayOfMonth)
            .build()

    fun ProtoDate.toLocalDateOrNull(): LocalDate? = WireValues.dateOrNull(year, month, day)

    fun timestamp(value: Instant): Timestamp =
        Timestamp
            .newBuilder()
            .setSeconds(value.epochSecond)
            .setNanos(value.nano)
            .build()

    fun restaurant(restaurant: Restaurant): ProtoRestaurant =
        ProtoRestaurant
            .newBuilder()
            .setId(uuid(restaurant.id))
            .setSlug(restaurant.slug)
            .setName(restaurant.name)
            .setDescription(restaurant.description.orEmpty())
            .setTimezone(restaurant.timezone)
            .setCurrency(restaurant.currency)
            .setLocale(restaurant.locale)
            .setPhone(restaurant.phone.orEmpty())
            .setEmail(restaurant.email.orEmpty())
            .setAddressLine(restaurant.addressLine.orEmpty())
            .setCity(restaurant.city.orEmpty())
            .setBookingHorizonDays(restaurant.bookingHorizonDays)
            .setMinPartySize(restaurant.minPartySize)
            .setMaxPartySize(restaurant.maxPartySize)
            .setStatus(restaurant.status)
            .setOwnerUserId(uuid(restaurant.ownerUserId))
            .setVersion(restaurant.version)
            .setTaxNumber(restaurant.taxNumber.orEmpty())
            .build()

    fun photo(photo: Photo): ProtoPhoto =
        ProtoPhoto
            .newBuilder()
            .setId(uuid(photo.id))
            .setCaption(photo.caption.orEmpty())
            .build()

    fun area(area: Area): ProtoArea =
        ProtoArea
            .newBuilder()
            .setId(uuid(area.id))
            .setName(area.name)
            .setDisplayOrder(area.displayOrder)
            .setIndoor(area.indoor)
            .setSmoking(area.smoking)
            .setStatus(area.status.name)
            .build()

    fun unit(unit: TableUnit): ProtoTableUnit =
        ProtoTableUnit
            .newBuilder()
            .setId(uuid(unit.id))
            .setLabel(unit.label)
            .setSeats(unit.seats)
            .setStatus(unit.status.name)
            .build()

    fun table(table: DiningTable): ProtoTable =
        ProtoTable
            .newBuilder()
            .setId(uuid(table.id))
            .setAreaId(uuidOrNull(table.areaId))
            .setLabel(table.label)
            .setSeatsMin(table.seatsMin)
            .setSeatsMax(table.seatsMax)
            .setShape(table.shape)
            .setPosX(table.posX)
            .setPosY(table.posY)
            .setWidth(table.width)
            .setHeight(table.height)
            .setRotation(table.rotation)
            .setCombinable(table.combinable)
            .setDivisible(table.divisible)
            .setStatus(table.status.name)
            .addAllUnits(table.units.map(::unit))
            .build()

    fun combination(combination: Combination): ProtoCombination =
        ProtoCombination
            .newBuilder()
            .setId(uuid(combination.id))
            .setLabel(combination.label)
            .setSeatsMin(combination.seatsMin)
            .setSeatsMax(combination.seatsMax)
            .setAutoAssignable(combination.autoAssignable)
            .setStatus(combination.status.name)
            .addAllTableUnitIds(combination.unitIds.map(::uuid))
            .build()

    fun publishedShift(shift: Shift): PublishedShift =
        PublishedShift
            .newBuilder()
            .setUserId(uuid(shift.staffUserId))
            .setStaffDisplayName(shift.staffDisplayName)
            .setStartsAt(timestamp(shift.startsAt))
            .setEndsAt(timestamp(shift.endsAt))
            .setPosition(shift.position)
            .build()

    fun turnTimeBand(band: TurnTimeBand): ProtoTurnTimeBand =
        ProtoTurnTimeBand
            .newBuilder()
            .setMinParty(band.minParty)
            .setMaxParty(band.maxParty)
            .setMinutes(band.minutes)
            .build()

    fun window(window: ResolvedWindow): ProtoBusinessDayWindow =
        ProtoBusinessDayWindow
            .newBuilder()
            .setName(window.name)
            .setOpensAt(timestamp(window.opensAt))
            .setClosesAt(timestamp(window.closesAt))
            .setLastSeatingAt(timestamp(window.lastSeatingAt))
            .setSlotMode(window.slotMode.name)
            .setSlotIntervalMinutes(window.slotIntervalMinutes)
            .setMaxCoversPerInterval(window.maxCoversPerInterval ?: 0)
            .addAllAreaIds(window.areaIds.map(::uuid))
            .build()

    fun tableException(exception: TableExceptionRow): ProtoTableException =
        ProtoTableException
            .newBuilder()
            .setTableId(uuid(exception.tableId))
            .setKind(exception.kind)
            .apply { exception.effectiveFrom?.let { setEffectiveFrom(timestamp(it)) } }
            .setReason(exception.reason.orEmpty())
            .build()

    fun businessDay(day: StoredDay): ProtoBusinessDay =
        ProtoBusinessDay
            .newBuilder()
            .setId(uuid(day.id))
            .setRestaurantId(uuid(day.restaurantId))
            .setDate(date(day.date))
            .setSource(day.source.name)
            .setStatus(day.status.name)
            .setNote(day.note.orEmpty())
            .addAllWindows(day.windows.map(::window))
            .addAllExceptions(day.exceptions.map(::tableException))
            .setVersion(day.version)
            .build()
}
