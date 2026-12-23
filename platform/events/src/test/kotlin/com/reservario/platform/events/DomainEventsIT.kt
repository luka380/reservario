package com.reservario.platform.events

import com.google.protobuf.Empty
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import com.reservario.contracts.common.v1.EventEnvelope
import com.reservario.platform.grpc.CallContext
import com.reservario.platform.messaging.OutboxRepository
import com.reservario.platform.testing.Containers
import io.grpc.Context
import org.junit.jupiter.api.Tag
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.jdbc.datasource.DataSourceTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.security.KeyPairGenerator
import java.time.Clock
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** What a consumer is told about an event besides the event itself. */
@Tag("integration")
class DomainEventsIT {
    private val dataSource = Containers.migrated("domain_events_it", "classpath:db/shared")
    private val jdbc = JdbcClient.create(dataSource)
    private val transactions = TransactionTemplate(DataSourceTransactionManager(dataSource))
    private val events = DomainEvents(OutboxRepository(jdbc), Clock.systemUTC(), "reservario.test.events.v1", "thing")

    private fun published(streamId: UUID): Pair<String, EventEnvelope> =
        jdbc
            .sql("SELECT partition_key, payload FROM outbox_event WHERE aggregate_id = :id")
            .param("id", streamId)
            .query { rs, _ -> rs.getString("partition_key") to EventEnvelope.parseFrom(rs.getBytes("payload")) }
            .single()

    private fun tokenOf(subject: UUID): String {
        val key =
            KeyPairGenerator
                .getInstance("RSA")
                .apply { initialize(2048) }
                .generateKeyPair()
                .private
        val claims = JWTClaimsSet.Builder().subject(subject.toString()).build()
        return SignedJWT(JWSHeader(JWSAlgorithm.RS256), claims).apply { sign(RSASSASigner(key)) }.serialize()
    }

    @Test
    fun `an event says who did it and stays in order with its restaurant`() {
        val restaurant = UUID.randomUUID()
        val stream = UUID.randomUUID()
        val waiter = UUID.randomUUID()

        Context
            .current()
            .withValue(CallContext.TOKEN, tokenOf(waiter))
            .withValue(CallContext.ACTOR_NAME, "Marko Petrović")
            .run {
                transactions.executeWithoutResult {
                    events.publish("thing.happened", restaurant, stream, Empty.getDefaultInstance())
                }
            }

        val (key, envelope) = published(stream)
        assertEquals(restaurant.toString(), key)
        assertEquals(waiter.toString(), envelope.actor.userId.value)
        assertEquals("Marko Petrović", envelope.actor.displayName)
        assertEquals("thing.happened", envelope.eventType)
    }

    @Test
    fun `an event nobody asked for names nobody`() {
        val stream = UUID.randomUUID()

        transactions.executeWithoutResult {
            events.publish("thing.expired", restaurantId = null, streamId = stream, payload = Empty.getDefaultInstance())
        }

        val (key, envelope) = published(stream)
        assertEquals(stream.toString(), key)
        assertFalse(envelope.hasRestaurantId())
        assertFalse(envelope.actor.hasUserId())
    }
}
