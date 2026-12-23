package com.reservario.platform.messaging

import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.jdbc.core.simple.JdbcClient
import org.springframework.kafka.core.KafkaTemplate
import org.springframework.kafka.listener.CommonErrorHandler
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.transaction.support.TransactionTemplate

/**
 * Both ends of Kafka. What Spring Boot already configures from properties, such as the
 * consumers and the serializers, is in `reservario-defaults.yml`.
 */
@AutoConfiguration
class MessagingAutoConfiguration {
    @Bean
    fun idempotentConsumer(jdbc: JdbcClient) = IdempotentConsumer(jdbc)

    @Bean
    fun kafkaErrorHandler(): CommonErrorHandler = redelivery()

    /** For services that have something to say. Without it their events would never leave the database. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty("reservario.outbox.enabled")
    @EnableScheduling
    class Outbox {
        @Bean
        fun outboxRepository(jdbc: JdbcClient) = OutboxRepository(jdbc)

        @Bean
        fun outboxPublisher(
            transactions: TransactionTemplate,
            repository: OutboxRepository,
            kafka: KafkaTemplate<String, ByteArray>,
        ) = OutboxPublisher(transactions, repository, KafkaEventPublisher(kafka))

        @Bean
        fun outboxDrainJob(
            publisher: OutboxPublisher,
            repository: OutboxRepository,
        ) = OutboxDrainJob(publisher, repository)
    }
}
