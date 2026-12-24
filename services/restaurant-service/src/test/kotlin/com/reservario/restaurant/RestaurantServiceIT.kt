package com.reservario.restaurant

import com.reservario.platform.grpc.GrpcServerRunner
import com.reservario.platform.testing.Containers
import com.reservario.restaurant.RestaurantWorld.House
import io.grpc.ManagedChannel
import io.grpc.ManagedChannelBuilder
import org.junit.jupiter.api.Tag
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource

/** The service on a random port with a database behind it, and one Spring context for every subclass. */
@Tag("integration")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(TestIdentityConfiguration::class)
abstract class RestaurantServiceIT {
    @Autowired private lateinit var grpcServer: GrpcServerRunner

    @Autowired private lateinit var jdbc: JdbcClient

    private val channel: ManagedChannel by lazy {
        ManagedChannelBuilder.forAddress("localhost", grpcServer.boundPort).usePlaintext().build()
    }
    protected val world by lazy { RestaurantWorld(channel) }

    protected fun eventsOf(house: House): List<String> =
        jdbc
            .sql("SELECT event_type FROM outbox_event WHERE partition_key = :restaurant ORDER BY created_at, id")
            .param("restaurant", house.id.toString())
            .query(String::class.java)
            .list()
            .filterNotNull()

    companion object {
        @JvmStatic
        @DynamicPropertySource
        fun properties(registry: DynamicPropertyRegistry) {
            registry.add("spring.datasource.url") { Containers.postgres.jdbcUrl }
            registry.add("spring.datasource.username") { Containers.postgres.username }
            registry.add("spring.datasource.password") { Containers.postgres.password }
            registry.add("reservario.grpc.port") { 0 }
            registry.add("reservario.identity.grpc-host") { "localhost" }
            registry.add("reservario.identity.grpc-port") { 1 }
            registry.add("reservario.services.reservation") { "localhost:${Neighbours.port}" }
            registry.add("reservario.services.ordering") { "localhost:${Neighbours.port}" }
            registry.add("spring.kafka.listener.auto-startup") { "false" }
        }
    }
}
