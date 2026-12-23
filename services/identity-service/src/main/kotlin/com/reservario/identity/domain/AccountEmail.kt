package com.reservario.identity.domain

data class AccountEmail(
    val to: String,
    val subject: String,
    val html: String,
)

/**
 * What identity-service writes to people, in Serbian first and in English below it.
 *
 * An account does not say which language its owner reads, and a guest who cannot get in cannot
 * be asked.
 */
object AccountEmails {
    fun passwordReset(
        user: UserAccount,
        link: String,
        validMinutes: Long,
    ) = AccountEmail(
        to = user.email,
        subject = "Nova lozinka za Reservario",
        html =
            page(
                greeting = user.displayName,
                serbian =
                    "Neko je, nadamo se vi, zatražio novu lozinku za ovaj nalog. " +
                        "Link važi $validMinutes minuta i može se iskoristiti jednom.",
                english =
                    "Someone, hopefully you, asked for a new password. " +
                        "The link works once, for $validMinutes minutes. If it was not you, ignore this message.",
                link = link,
                action = "Izaberite novu lozinku",
                footer = "Ako to niste bili vi, ne morate ništa da radite: lozinka ostaje ista.",
            ),
    )

    fun verification(
        user: UserAccount,
        link: String,
        validHours: Long,
    ) = AccountEmail(
        to = user.email,
        subject = "Potvrdite email adresu za Reservario",
        html =
            page(
                greeting = user.displayName,
                serbian = "Potvrdite da je ova adresa vaša. Link važi $validHours sata i može se iskoristiti jednom.",
                english = "Please confirm that this address is yours. The link works once, for $validHours hours.",
                link = link,
                action = "Potvrdite adresu",
                footer = "Ako niste otvarali nalog na Reservariu, obrišite ovu poruku.",
            ),
    )

    fun passwordChanged(user: UserAccount) =
        AccountEmail(
            to = user.email,
            subject = "Lozinka je promenjena",
            html =
                page(
                    greeting = user.displayName,
                    serbian = "Lozinka za vaš nalog je upravo promenjena, a ostali uređaji su odjavljeni.",
                    english = "The password of your account has just been changed, and other devices were signed out.",
                    footer = "Ako to niste bili vi, odmah zatražite novu lozinku na stranici za prijavu.",
                ),
        )

    private fun page(
        greeting: String,
        serbian: String,
        english: String,
        footer: String,
        link: String? = null,
        action: String = "",
    ): String {
        val button =
            link?.let {
                """<p><a href="${escape(it)}" style="background:#8a3b12;color:#fff;padding:12px 20px;""" +
                    """border-radius:6px;text-decoration:none;display:inline-block">${escape(action)}</a></p>""" +
                    """<p style="font-size:13px;color:#555">${escape(it)}</p>"""
            }
        return """
            <div style="font-family:sans-serif;max-width:520px;margin:0 auto;color:#222">
              <p>Zdravo, ${escape(greeting)},</p>
              <p>${escape(serbian)}</p>
              ${button.orEmpty()}
              <p style="color:#555">${escape(footer)}</p>
              <p lang="en" style="font-size:13px;color:#555">${escape(english)}</p>
            </div>
            """.trimIndent()
    }

    /** The name is whatever the person typed when they registered. */
    private fun escape(value: String) =
        value
            .replace("&", "&amp;")
            .replace("<", "&lt;")
            .replace(">", "&gt;")
            .replace("\"", "&quot;")
}
