package com.reservario.gateway.web

import org.springframework.http.server.reactive.ServerHttpRequest
import org.springframework.stereotype.Component

/**
 * What the services say to people, in the language of whoever is asking.
 *
 * They say it in Serbian. A guest who reads English gets it from the catalogue, with names and
 * numbers put back where they were.
 */
@Component
class Translations {
    private class Phrase(
        serbian: String,
        private val english: List<String>,
    ) {
        private val pattern = Regex(serbian.split(GAP).joinToString("(.*?)") { Regex.escape(it) }, RegexOption.DOT_MATCHES_ALL)

        fun translate(
            message: String,
            again: (String) -> String,
        ): String? {
            val gaps =
                pattern
                    .matchEntire(message)
                    ?.groupValues
                    ?.drop(1)
                    ?.map(again) ?: return null
            return english.withIndex().joinToString("") { (index, part) -> part + gaps.getOrElse(index) { "" } }
        }
    }

    /** The most words first, so that "The booking is {} and cannot be changed" is tried before "The booking is {}". */
    private val phrases: List<Phrase> =
        checkNotNull(javaClass.getResource("/messages-en.tsv")) { "messages-en.tsv is missing" }
            .readText()
            .lines()
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .map { it.split('\t') }
            .sortedByDescending { (serbian) -> serbian.length }
            .map { (serbian, english) -> Phrase(serbian, english.split(GAP)) }

    /** Null when there is no English for it. */
    fun english(message: String): String? = phrases.firstNotNullOfOrNull { it.translate(message) { gap -> english(gap) ?: gap } }

    fun forReader(
        message: String,
        request: ServerHttpRequest,
    ): String = if (readsEnglish(request)) english(message) ?: message else message

    private fun readsEnglish(request: ServerHttpRequest): Boolean =
        request.headers
            .getFirst("Accept-Language")
            .orEmpty()
            .startsWith("en", ignoreCase = true)

    private companion object {
        const val GAP = "{}"
    }
}
