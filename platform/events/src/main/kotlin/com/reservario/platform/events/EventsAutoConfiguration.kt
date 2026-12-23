package com.reservario.platform.events

import com.reservario.platform.messaging.IdempotentConsumer
import org.springframework.boot.autoconfigure.AutoConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.transaction.support.TransactionTemplate

@AutoConfiguration
class EventsAutoConfiguration {
    @Bean
    fun eventReader(
        idempotency: IdempotentConsumer,
        transactions: TransactionTemplate,
    ) = EventReader(idempotency, transactions)
}
