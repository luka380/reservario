package com.reservario.gateway.web

import com.reservario.platform.core.error.DomainError
import org.springframework.mock.http.server.reactive.MockServerHttpRequest
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TranslationsTest {
    private val translations = Translations()

    @Test
    fun `names and numbers stay where they belong`() {
        assertEquals(
            "Table 'T5' is split. Put it back together, then change the seats.",
            translations.english("Sto 'T5' je podeljen. Spojite ga pa menjajte broj mesta."),
        )
        assertEquals("The largest party: from 2 to 20", translations.english("Najveći broj gostiju: od 2 do 20"))
        assertEquals("The booking is cancelled and cannot be changed", translations.english("Rezervacija je otkazana i ne može se menjati"))
        assertNull(translations.english("Nešto što niko nije preveo"))
    }

    @Test
    fun `everybody is answered in the language they read`() {
        fun asked(language: String?) =
            translations.forReader(
                "Obavezan",
                MockServerHttpRequest.get("/").apply { language?.let { header("Accept-Language", it) } }.build(),
            )

        assertEquals("Obavezan", asked(null))
        assertEquals("Obavezan", asked("sr-Latn-RS,en;q=0.5"))
        assertEquals("Required", asked("en-GB,sr;q=0.8"))
    }

    @Test
    fun `whatever is missing is named in English too`() {
        val missing = DomainError.NotFound.MISSING.values + DomainError.NotFound("anything else", "1").message

        assertEquals(emptyList(), missing.filter { translations.english(it) == null })
    }

    /** Read from the sources, so that a new message without English fails here and not in front of a guest. */
    @Test
    fun `everything the services say to people has English`() {
        val sources =
            listOf("services", "platform")
                .flatMap { File("../../$it").walkTopDown().toList() }
                .filter { it.extension == "kt" && "/src/main/" in it.path }
        val said = sources.flatMap { messagesIn(it.readText()) }.toSet()

        assertTrue(said.size > 150, "only ${said.size} messages found; the way to find them no longer works")
        assertEquals(emptyList(), said.filter { translations.english(it) == null })
    }

    /** The sentences handed to whatever refuses a request, with `x` for what is put into them. */
    private fun messagesIn(source: String): List<String> =
        REFUSALS.findAll(source).flatMap { found -> literalsOf(source, found.range.last + 1) }.toList()

    private fun literalsOf(
        source: String,
        start: Int,
    ): List<String> {
        val literals = mutableListOf<String>()
        var depth = 1
        var at = start
        while (depth > 0 && at < source.length) {
            when (source[at]) {
                '(' -> depth++
                ')' -> depth--
                '"' -> {
                    val (text, end) = literalAt(source, at + 1)
                    if (' ' in text || text.any { it.code > ASCII }) literals += text
                    at = end
                }
            }
            at++
        }
        return literals
    }

    private fun literalAt(
        source: String,
        start: Int,
    ): Pair<String, Int> {
        val text = StringBuilder()
        var at = start
        while (source[at] != '"') {
            if (source[at] == '$') {
                val end = TEMPLATE.matchAt(source, at)?.range?.last
                if (end != null) {
                    text.append('x')
                    at = end + 1
                    continue
                }
            }
            text.append(source[at])
            at++
        }
        return text.toString() to at
    }

    private companion object {
        const val ASCII = 127
        val REFUSALS = Regex("""(DomainError\.(Conflict|Invalid)|requireField|ConstraintViolations\.translating|GatewayException)\(""")
        val TEMPLATE = Regex("""\$(\{([^{}]|\{[^{}]*\})*\}|\w+)""")
    }
}
