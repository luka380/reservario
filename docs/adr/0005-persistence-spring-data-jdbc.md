# ADR-0005 — Spring Data JDBC and JdbcClient, not JPA or jOOQ

**Status:** Accepted · 2026-08-29

## Context
The schema leans on PostgreSQL features an ORM abstracts badly: `tstzrange`, GiST exclusion constraints, `int4range`, `text[]`, `jsonb`, `FOR UPDATE SKIP LOCKED`, and `NULLS NOT DISTINCT` indexes. Kotlin also prefers immutable data classes, which JPA's proxying and dirty-checking fight.

## Decision
**Spring Data JDBC** for aggregate persistence, **`JdbcClient`** for anything expressive. Flyway owns the schema; the code never generates DDL.

## Consequences
- Aggregates are immutable Kotlin `data class`es; no `kotlin-jpa`/`noarg` plugins, no lazy-loading exceptions, no first-level-cache surprises.
- Aggregate boundaries become explicit: Spring Data JDBC saves an aggregate whole, which matches how reservations, sessions and bills actually behave.
- The interesting SQL is visible in the repository next to the constraint it relies on — which is the point of a project whose centrepiece is the schema.
- No codegen step, so the build stays fast and a fresh clone compiles without a database.
- Cost: no automatic lazy associations. Cross-aggregate reads are explicit queries. Accepted deliberately.

## Alternatives
- **JPA/Hibernate** — the familiar default, but ranges, exclusions and `SKIP LOCKED` all end as native queries anyway, and Kotlin needs compiler plugins to make entities work at all.
- **jOOQ** — arguably the best fit technically, and beautiful for this schema, but it adds a codegen step bound to a live database or a schema dump. Rejected on build complexity, not on merit.
