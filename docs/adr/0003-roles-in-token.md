# ADR-0003 — Roles in the token, permissions from a cached catalogue

**Status:** Accepted · 2026-08-29

## Context
Authorisation is fine-grained: ~30 permission keys, scoped per restaurant. A token could carry the resolved permissions, or carry roles and let services resolve them.

Baking permissions in makes every request self-contained but freezes authorisation for the token's lifetime: a server demoted mid-shift keeps `order:void` for up to ten minutes. It also grows the token for anyone holding roles at several restaurants.

## Decision
The access token carries `sub`, `sid`, `name`, per-restaurant **roles**, and `perm_ver`. Services resolve roles to permissions through a Redis-cached catalogue keyed by `perm_ver`, refreshed from identity-service on a miss.

## Consequences
- Tokens stay ~600 bytes regardless of how many restaurants a user works at.
- A permission change bumps `perm_ver`, which invalidates every cached copy at once and takes effect on the **next request**.
- One Redis lookup per request, usually already warm in-process behind a short-lived local cache.
- Redis being down degrades to a gRPC call to identity-service, not an outage.
- Immediate logout is handled separately by a `denylist:{sid}` entry that lives no longer than the access token.

## Amendment · 2026-12-23
The catalogue is kept in each service's memory rather than in Redis, and refetched when a token names a newer `perm_ver`. The roles in a token have the same problem as permissions would have had, though: they are as old as the token. The gateway therefore also refuses tokens issued before their holder's roles or password last changed, which it learns from identity-service's events. For that a token also says to the millisecond when it was issued (`iat_ms`): `iat` counts whole seconds, and a token from the same second would have lived on. The browser answers by renewing its token, so a change of role is felt at the next request. The services themselves do not look, so on their own ports an old token is good until it expires; only the gateway is reachable from outside.
