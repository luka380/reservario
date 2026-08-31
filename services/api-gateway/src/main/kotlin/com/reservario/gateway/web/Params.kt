package com.reservario.gateway.web

import com.google.protobuf.Timestamp
import com.reservario.contracts.common.v1.BusinessDate
import com.reservario.contracts.common.v1.Money
import com.reservario.contracts.common.v1.Uuid
import org.springframework.http.HttpStatus
import java.time.Instant
import java.time.LocalDate
import java.time.format.DateTimeParseException

/** Turning query strings and path variables into contract types, with readable failures. */
object Params {
    fun uuid(
        raw: String,
        field: String = "id",
    ): Uuid =
        try {
            Uuid
                .newBuilder()
                .setValue(
                    java.util.UUID
                        .fromString(raw)
                        .toString(),
                ).build()
        } catch (_: IllegalArgumentException) {
            throw GatewayException(HttpStatus.BAD_REQUEST, "INVALID", "Neispravan identifikator", mapOf("field" to field))
        }

    fun uuidOrEmpty(raw: String?): Uuid = raw?.takeIf(String::isNotBlank)?.let { uuid(it) } ?: Uuid.getDefaultInstance()

    fun date(
        raw: String,
        field: String = "date",
    ): BusinessDate =
        try {
            LocalDate.parse(raw).let {
                BusinessDate
                    .newBuilder()
                    .setYear(it.year)
                    .setMonth(it.monthValue)
                    .setDay(it.dayOfMonth)
                    .build()
            }
        } catch (_: DateTimeParseException) {
            throw GatewayException(
                HttpStatus.BAD_REQUEST,
                "INVALID",
                "Datum mora biti u obliku GGGG-MM-DD",
                mapOf("field" to field),
            )
        }

    fun instant(
        raw: String?,
        field: String = "at",
    ): Timestamp? =
        raw?.takeIf(String::isNotBlank)?.let {
            try {
                Instant.parse(it).let { value ->
                    Timestamp
                        .newBuilder()
                        .setSeconds(value.epochSecond)
                        .setNanos(value.nano)
                        .build()
                }
            } catch (_: DateTimeParseException) {
                throw GatewayException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID",
                    "Vreme mora biti u ISO-8601 obliku",
                    mapOf("field" to field),
                )
            }
        }

    fun money(
        minor: Long,
        currency: String = "RSD",
    ): Money =
        Money
            .newBuilder()
            .setAmountMinor(minor)
            .setCurrency(currency)
            .build()
}
