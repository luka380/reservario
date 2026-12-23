package com.reservario.ordering.domain

import java.math.BigDecimal
import java.util.UUID

/** What a dish is, before anybody has priced it. */
data class MenuItemSpec(
    val id: UUID?,
    val sectionId: UUID,
    val sku: String?,
    val name: String,
    val description: String?,
    /** Null charges the restaurant's default rate. */
    val taxRateId: UUID?,
    val allergens: List<String> = emptyList(),
    val tags: List<String> = emptyList(),
    val prepStation: String? = null,
    val displayOrder: Int = 0,
    val modifierGroupIds: List<UUID> = emptyList(),
) {
    fun validate() {
        requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Naziv jela je obavezan, najviše $MAX_NAME znakova")
        requireField(description.orEmpty().length <= MAX_TEXT, "description", "Opis je predugačak")
        requireField(prepStation == null || prepStation in STATIONS, "prepStation", "Nepoznata stanica: $prepStation")
        requireField((allergens + tags).all { it.length <= MAX_NAME }, "tags", "Oznaka je predugačka")
    }

    private companion object {
        const val MAX_NAME = 120
        const val MAX_TEXT = 1000
        val STATIONS = setOf("KITCHEN", "BAR", "DESSERT")
    }
}

data class ModifierOptionSpec(
    val id: UUID?,
    val name: String,
    val priceDelta: BigDecimal,
)

/** Choices offered with a dish. A group whose minimum is above zero has to be answered. */
data class ModifierGroupSpec(
    val id: UUID?,
    val name: String,
    val minSelect: Int,
    val maxSelect: Int,
    val options: List<ModifierOptionSpec>,
) {
    fun validate() {
        requireField(name.isNotBlank() && name.length <= MAX_NAME, "name", "Naziv grupe je obavezan")
        requireField(options.isNotEmpty(), "options", "Dodajte bar jednu mogućnost")
        requireField(options.all { it.name.isNotBlank() && it.name.length <= MAX_NAME }, "options", "Svaka mogućnost mora imati ime")
        requireField(options.all { it.priceDelta.signum() >= 0 }, "options", "Doplata ne može biti manja od nule")
        requireField(minSelect >= 0 && maxSelect >= maxOf(minSelect, 1), "maxSelect", "Najviše izbora ne može biti manje od najmanje")
        requireField(minSelect <= options.size, "minSelect", "Traži se više izbora nego što ih ima")
    }

    private companion object {
        const val MAX_NAME = 80
    }
}
