package com.reservario.restaurant.domain

import com.reservario.platform.core.error.DomainError
import java.util.UUID
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class RestaurantTest {
    private val restaurant =
        Restaurant(id = UUID.randomUUID(), slug = "kod-tri-lipe", name = "Kod tri lipe", ownerUserId = UUID.randomUUID())

    private fun refusedField(restaurant: Restaurant) = assertFailsWith<DomainError.Invalid> { restaurant.validate() }.metadata["field"]

    @Test
    fun `contact details are optional`() = restaurant.validate()

    @Test
    fun `nothing a person types may be endless`() {
        val endless = "a".repeat(50_000)

        assertEquals("name", refusedField(restaurant.copy(name = endless)))
        assertEquals("description", refusedField(restaurant.copy(description = endless)))
        assertEquals("phone", refusedField(restaurant.copy(phone = endless)))
        assertEquals("email", refusedField(restaurant.copy(email = "$endless@example.com")))
        assertEquals("addressLine", refusedField(restaurant.copy(addressLine = endless)))
        assertEquals("city", refusedField(restaurant.copy(city = endless)))
    }

    @Test
    fun `an email address has to look like one`() {
        restaurant.copy(email = "info@trilipe.rs").validate()

        assertEquals("email", refusedField(restaurant.copy(email = "nije adresa")))
    }
}
