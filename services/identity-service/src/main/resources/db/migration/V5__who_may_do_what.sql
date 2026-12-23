-- CUSTOMER is a role on the whole platform, so whatever it grants it grants at every
-- restaurant. `reservation:cancel` let any guest cancel anybody's booking, and
-- `reservation:create` let them book as if they were the staff, past the rules for guests.
-- A guest needs neither: booking online takes no permission, and their own bookings are
-- theirs because they made them.
DELETE FROM role_permission
WHERE role_id = (SELECT id FROM role WHERE key = 'CUSTOMER')
  AND permission_id IN (SELECT id FROM permission WHERE resource = 'reservation');

INSERT INTO permission (id, key, resource, action, description) VALUES
  (gen_random_uuid(), 'payment:refund', 'payment', 'refund', 'Give a guest their money back');

-- Whoever runs the restaurant day to day could change its hours but not its tables, and the
-- waiter who brings the bill could not split it.
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM (VALUES
    ('OWNER',     'payment:refund'),
    ('MANAGER',   'floorplan:manage'),
    ('MANAGER',   'report:view'),
    ('MANAGER',   'payment:refund'),
    ('SERVER',    'bill:split'),
    ('BARTENDER', 'schedule:read'),
    ('BARTENDER', 'reservation:read'),
    ('BARTENDER', 'reservation:seat'),
    ('BARTENDER', 'bill:split')
) AS granted (role_key, permission_key)
JOIN role r ON r.key = granted.role_key
JOIN permission p ON p.key = granted.permission_key;

UPDATE permission_version SET version = version + 1, updated_at = now() WHERE id;
