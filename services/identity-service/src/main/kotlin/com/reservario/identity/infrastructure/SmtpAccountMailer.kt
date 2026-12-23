package com.reservario.identity.infrastructure

import com.reservario.identity.application.AccountMailer
import com.reservario.identity.domain.AccountEmail
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.mail.MailException
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.stereotype.Component
import java.util.concurrent.Executor

/**
 * Hands messages to the mail server in the background.
 *
 * Not through the outbox like everything else that leaves this service: the message holds a
 * link that opens the account, and the outbox keeps what it sends, as do Kafka and the
 * timeline (ADR-0011). What that costs is that a message is lost if the service stops at that
 * moment, and the person presses "send again".
 *
 * In the background for a second reason: how long an answer takes must not tell whether an
 * address has an account.
 */
@Component
class SmtpAccountMailer(
    private val mailSender: JavaMailSender,
    @Qualifier("accountMailExecutor") private val executor: Executor,
    @Value("\${reservario.mail.from}") private val from: String,
) : AccountMailer {
    private val log = LoggerFactory.getLogger(javaClass)

    override fun send(email: AccountEmail) {
        executor.execute {
            try {
                val message = mailSender.createMimeMessage()
                MimeMessageHelper(message, false, "UTF-8").apply {
                    setFrom(from)
                    setTo(email.to)
                    setSubject(email.subject)
                    setText(email.html, true)
                }
                mailSender.send(message)
            } catch (e: MailException) {
                // The subject and nothing else: the body is as good as a password.
                log.error("could not send '{}'", email.subject, e)
            }
        }
    }
}
