package com.reservario.gateway.events

import com.reservario.platform.testing.Containers
import org.junit.jupiter.api.Tag
import org.springframework.kafka.core.KafkaAdmin
import reactor.test.StepVerifier
import java.time.Duration
import kotlin.test.Test

@Tag("integration")
class FeedHealthIT {
    @Test
    fun `the screens hear when nothing reaches the gateway any more, and when it does again`() {
        val kafka = Containers.kafka
        val feed = FeedHealth(KafkaAdmin(mapOf<String, Any>("bootstrap.servers" to kafka.bootstrapServers)))
        feed.check()
        feed.check()

        StepVerifier
            .create(feed.changes())
            .then { Containers.whileHung(kafka) { feed.check() } }
            .expectNext(false)
            .then { feed.check() }
            .expectNext(true)
            .thenCancel()
            .verify(Duration.ofSeconds(30))
        feed.destroy()
    }
}
