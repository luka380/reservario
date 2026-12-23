package com.reservario.reservation.config

import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.scheduling.annotation.EnableScheduling
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder

@Configuration
@EnableScheduling
class ReservationConfiguration {
    /** Instants and dates go into Mongo and Redis as ISO strings, not as epoch numbers. */
    @Bean
    @Qualifier("projectionObjectMapper")
    fun projectionObjectMapper(): JsonMapper = jacksonMapperBuilder().build()
}
