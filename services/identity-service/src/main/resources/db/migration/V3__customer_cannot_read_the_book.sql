-- A customer's CUSTOMER role is granted at GLOBAL scope, because a guest books at whichever
-- restaurant they like rather than belonging to one. A global role applies at every
-- restaurant by design — that is what makes ADMIN work — so every grant CUSTOMER holds is a
-- grant it holds *everywhere*.
--
-- `reservation:read` is the permission that guards a restaurant's book: the evening's
-- bookings, with guest names and phone numbers. Held globally, it let any registered user
-- read any restaurant's guest list.
--
-- Nothing a guest legitimately does needed it. Reading their own booking is authorised by
-- ownership, which is checked before any permission, and listing their own bookings goes
-- through the guest-user path that never consults the catalogue at all.

DELETE FROM role_permission
WHERE role_id = (SELECT id FROM role WHERE key = 'CUSTOMER')
  AND permission_id = (SELECT id FROM permission WHERE key = 'reservation:read');

-- Every cached catalogue and every token minted against the old version is now stale.
UPDATE permission_version SET version = version + 1, updated_at = now() WHERE id;
