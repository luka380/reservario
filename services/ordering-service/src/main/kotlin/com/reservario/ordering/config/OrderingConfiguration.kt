package com.reservario.ordering.config

import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.data.mongodb.core.convert.MongoCustomConversions
import org.springframework.scheduling.annotation.EnableScheduling
import tools.jackson.databind.ObjectMapper
import tools.jackson.module.kotlin.jacksonMapperBuilder

@Configuration
@EnableScheduling
class OrderingConfiguration {
    @Bean
    fun objectMapper(): ObjectMapper = jacksonMapperBuilder().build()

    /** Prices keep their two decimals in MongoDB instead of becoming text or a float. */
    @Bean
    fun mongoConversions(): MongoCustomConversions =
        MongoCustomConversions.create { it.bigDecimal(MongoCustomConversions.BigDecimalRepresentation.DECIMAL128) }
}
