# ADR-0011 — Account e-mails go straight to the mail server

**Status:** Accepted · 2026-12-23

## Context
Everything else a person is told goes through the outbox, Kafka and notification-service. A password reset or a confirmation carries a link with a token that opens the account. identity-service stores only the token's hash, and a Kafka topic is kept forever: an event with the link in it would be a password lying in a log that every service can read.

## Decision
identity-service sends these two messages itself, over SMTP, after the transaction that stored the hash has committed. No event carries a token.

## Consequences
- A message can be lost, if the service stops between the commit and the sending or the mail server is away. The person asks for another, and the screen says how. That is acceptable here and would not be for a booking confirmation, which nobody would know to ask for.
- Sending happens in the background, so that the answer takes as long for an address with an account as for one without.
- Two services need the mail settings. Compose gives both the same ones.
