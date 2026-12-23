package com.reservario.restaurant.domain

/** How long a party of [minParty] to [maxParty] keeps a table. */
data class TurnTimeBand(
    val minParty: Int,
    val maxParty: Int,
    val minutes: Int,
) {
    companion object {
        private val MINUTES = 15..480

        fun validateAll(bands: List<TurnTimeBand>) {
            bands.forEach {
                requireField(it.minParty >= 1 && it.maxParty >= it.minParty, "bands", "Opseg ${it.minParty}-${it.maxParty} nije ispravan")
                requireField(it.minutes in MINUTES, "bands", "Trajanje mora biti od ${MINUTES.first} do ${MINUTES.last} minuta")
            }
            bands.sortedBy { it.minParty }.zipWithNext().forEach { (smaller, larger) ->
                requireField(
                    larger.minParty > smaller.maxParty,
                    "bands",
                    "Opsezi ${smaller.minParty}-${smaller.maxParty} i ${larger.minParty}-${larger.maxParty} se preklapaju",
                )
            }
        }
    }
}
