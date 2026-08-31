package com.reservario.gateway.web

import com.google.protobuf.Message
import com.google.protobuf.util.JsonFormat
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.stereotype.Component

/**
 * Renders a protobuf reply as the JSON the browser receives.
 *
 * The wire shape is derived from the contract rather than from a hand-written DTO, so the
 * web client's generated types and the services' messages cannot drift apart — which is
 * exactly how the previous project ended up with a frontend expecting an object and a
 * backend returning a bare string.
 */
@Component
class ProtoJson {
    private val printer: JsonFormat.Printer =
        JsonFormat
            .printer()
            .alwaysPrintFieldsWithNoPresence()
            .omittingInsignificantWhitespace()

    private val parser: JsonFormat.Parser = JsonFormat.parser().ignoringUnknownFields()

    fun render(message: Message): String = printer.print(message)

    /**
     * Fills a request message from the JSON the browser sent.
     *
     * Unknown fields are ignored so an older client does not break against a newer contract.
     * Fields the server owns — the restaurant in the path, the actor in the token — are set
     * by the caller of this function *after* parsing, so a body cannot override them.
     */
    fun <B : Message.Builder> parse(
        body: String?,
        builder: B,
    ): B {
        if (!body.isNullOrBlank()) {
            try {
                parser.merge(body, builder)
            } catch (e: com.google.protobuf.InvalidProtocolBufferException) {
                // Protobuf's message names the offending field, which is the useful half; the
                // cause is carried so a stack trace still leads back here.
                throw GatewayException(
                    HttpStatus.BAD_REQUEST,
                    "INVALID",
                    e.message ?: "Telo zahteva nije ispravno",
                    cause = e,
                )
            }
        }
        return builder
    }

    fun ok(message: Message): ResponseEntity<String> =
        ResponseEntity
            .ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(render(message))

    fun created(message: Message): ResponseEntity<String> =
        ResponseEntity
            .status(HttpStatus.CREATED)
            .contentType(MediaType.APPLICATION_JSON)
            .body(render(message))
}
