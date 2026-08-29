package com.reservario.platform.grpc

import io.grpc.Context
import io.grpc.Metadata
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Everything a call carries besides its request message.
 *
 * The access token is forwarded verbatim rather than being unpacked into identity
 * headers by the caller. A service that trusted an `x-user-id` header would be
 * bypassable by anyone who could reach its port directly.
 */
object CallContext {
    val CORRELATION: Context.Key<UUID> = Context.key("reservario-correlation-id")
    val TOKEN: Context.Key<String?> = Context.key("reservario-access-token")
    val ACTOR_NAME: Context.Key<String?> = Context.key("reservario-actor-display")
    val IDEMPOTENCY_KEY: Context.Key<String?> = Context.key("reservario-idempotency-key")

    val CORRELATION_HEADER: Metadata.Key<String> =
        Metadata.Key.of("x-correlation-id", Metadata.ASCII_STRING_MARSHALLER)
    val AUTH_HEADER: Metadata.Key<String> =
        Metadata.Key.of("authorization", Metadata.ASCII_STRING_MARSHALLER)

    /**
     * Binary, not ASCII. gRPC's ASCII marshaller silently replaces anything outside
     * 0x20-0x7E with '?', which would turn "Marko Petrović" into "Marko Petrovi?" in
     * every timeline snapshot. Serbian names are the common case here, not an edge case.
     */
    val ACTOR_HEADER: Metadata.Key<ByteArray> =
        Metadata.Key.of("x-actor-display-bin", Metadata.BINARY_BYTE_MARSHALLER)
    val IDEMPOTENCY_HEADER: Metadata.Key<String> =
        Metadata.Key.of("x-idempotency-key", Metadata.ASCII_STRING_MARSHALLER)

    fun correlationId(): UUID = CORRELATION.get() ?: UUID(0, 0)

    fun token(): String? = TOKEN.get()

    fun actorName(): String? = ACTOR_NAME.get()

    fun encodeActor(displayName: String): ByteArray = displayName.toByteArray(StandardCharsets.UTF_8)

    fun decodeActor(raw: ByteArray?): String? = raw?.toString(StandardCharsets.UTF_8)

    fun idempotencyKey(): String? = IDEMPOTENCY_KEY.get()
}
