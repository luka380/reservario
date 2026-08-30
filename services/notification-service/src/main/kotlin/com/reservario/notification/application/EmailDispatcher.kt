package com.reservario.notification.application

import com.reservario.notification.infrastructure.EmailRepository
import jakarta.mail.internet.MimeMessage
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.mail.javamail.MimeMessageHelper
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import org.springframework.transaction.support.TransactionTemplate
import java.time.Clock
import java.time.Instant

/**
 * Sends the queued mail.
 *
 * Claim, send and mark happen in one transaction so the row lock lasts as long as the send
 * does, and a failure is a mail-server problem rather than a database one — the transaction
 * stays usable, so the attempt is still counted. After five attempts the message is left in
 * FAILED with its error rather than retried forever.
 */
@Component
class EmailDispatcher(
    private val emails: EmailRepository,
    private val mailSender: JavaMailSender,
    private val transactions: TransactionTemplate,
    private val clock: Clock,
    @Value("\${reservario.mail.from}") private val from: String,
    @Value("\${reservario.mail.batch-size:20}") private val batchSize: Int,
) {
    private val log = LoggerFactory.getLogger(javaClass)

    @Scheduled(fixedDelayString = "\${reservario.mail.interval-ms:2000}")
    fun dispatch() {
        runCatching { sendBatch() }
            .onFailure { log.error("email dispatch failed", it) }
    }

    fun sendBatch(): Int =
        transactions.execute { _ ->
            val batch = emails.claim(batchSize)
            if (batch.isEmpty()) return@execute 0

            var sent = 0
            batch.forEach { pending ->
                try {
                    mailSender.send(compose(pending.to, pending.subject, pending.html))
                    emails.markSent(pending.id, Instant.now(clock))
                    sent++
                } catch (e: Exception) {
                    log.warn("could not send mail {} to {}", pending.id, pending.to, e)
                    emails.markAttemptFailed(pending.id, e.message ?: e.javaClass.name, MAX_ATTEMPTS)
                }
            }
            sent
        } ?: 0

    private fun compose(
        to: String,
        subject: String,
        html: String,
    ): MimeMessage =
        mailSender.createMimeMessage().also { message ->
            MimeMessageHelper(message, false, "UTF-8").apply {
                setFrom(from)
                setTo(to)
                setSubject(subject)
                setText(html, true)
            }
        }

    private companion object {
        const val MAX_ATTEMPTS = 5
    }
}
