-- The permission catalogue. Authorisation is data: adding a capability is a migration,
-- not an `if` somewhere in a service.

INSERT INTO permission (id, key, resource, action, description) VALUES
  (gen_random_uuid(), '*',                        '*',           '*',            'Everything. Reserved for ADMIN.'),
  (gen_random_uuid(), 'restaurant:read',          'restaurant',  'read',         'View a restaurant and its public details'),
  (gen_random_uuid(), 'restaurant:write',         'restaurant',  'write',        'Change a restaurant''s details and settings'),
  (gen_random_uuid(), 'floorplan:manage',         'floorplan',   'manage',       'Edit areas, table positions and combinations'),
  (gen_random_uuid(), 'table:manage',             'table',       'manage',       'Change a table''s status, split or join it'),
  (gen_random_uuid(), 'schedule:read',            'schedule',    'read',         'View opening hours and service windows'),
  (gen_random_uuid(), 'schedule:write:template',  'schedule',    'write',        'Edit the recurring schedule rules'),
  (gen_random_uuid(), 'schedule:write:today',     'schedule',    'write_today',  'Adjust today''s schedule only'),
  (gen_random_uuid(), 'schedule:override:future', 'schedule',    'override',     'Override the schedule for a specific future date'),
  (gen_random_uuid(), 'reservation:read',         'reservation', 'read',         'View reservations'),
  (gen_random_uuid(), 'reservation:create',       'reservation', 'create',       'Make a reservation'),
  (gen_random_uuid(), 'reservation:modify',       'reservation', 'modify',       'Change an existing reservation'),
  (gen_random_uuid(), 'reservation:cancel',       'reservation', 'cancel',       'Cancel a reservation'),
  (gen_random_uuid(), 'reservation:seat',         'reservation', 'seat',         'Seat a party and open a table session'),
  (gen_random_uuid(), 'reservation:assign',       'reservation', 'assign',       'Assign, merge or divide tables for a reservation'),
  (gen_random_uuid(), 'reservation:override',     'reservation', 'override',     'Book outside the normal rules'),
  (gen_random_uuid(), 'staff:read',               'staff',       'read',         'View staff'),
  (gen_random_uuid(), 'staff:manage',             'staff',       'manage',       'Add, edit and deactivate staff'),
  (gen_random_uuid(), 'shift:manage',             'shift',       'manage',       'Plan and publish shifts'),
  (gen_random_uuid(), 'assignment:manage',        'assignment',  'manage',       'Assign servers to tables, areas or sections'),
  (gen_random_uuid(), 'menu:read',                'menu',        'read',         'View the menu'),
  (gen_random_uuid(), 'menu:manage',              'menu',        'manage',       'Edit menu sections, items and modifiers'),
  (gen_random_uuid(), 'price:manage',             'price',       'manage',       'Edit price lists and item prices'),
  (gen_random_uuid(), 'order:create',             'order',       'create',       'Open an order and add lines'),
  (gen_random_uuid(), 'order:modify',             'order',       'modify',       'Change or fire order lines'),
  (gen_random_uuid(), 'order:void',               'order',       'void',         'Void an order line'),
  (gen_random_uuid(), 'discount:apply',           'discount',    'apply',        'Apply a discount'),
  (gen_random_uuid(), 'bill:split',               'bill',        'split',        'Split a bill'),
  (gen_random_uuid(), 'payment:take',             'payment',     'take',         'Take a payment'),
  (gen_random_uuid(), 'receipt:issue',            'receipt',     'issue',        'Issue a receipt'),
  (gen_random_uuid(), 'receipt:reprint',          'receipt',     'reprint',      'Reprint an issued receipt'),
  (gen_random_uuid(), 'report:view',              'report',      'view',         'View reports and figures'),
  (gen_random_uuid(), 'timeline:read',            'timeline',    'read',         'Read the restaurant''s history'),
  (gen_random_uuid(), 'user:manage',              'user',        'manage',       'Assign and revoke roles');

INSERT INTO role (id, key, name, description, is_system, assignable_scope) VALUES
  (gen_random_uuid(), 'CUSTOMER',  'Gost',       'Books tables and manages their own reservations', true, 'GLOBAL'),
  (gen_random_uuid(), 'SERVER',    'Konobar',    'Serves tables, takes orders and payments',        true, 'RESTAURANT'),
  (gen_random_uuid(), 'HOST',      'Domaćin',    'Runs the door and the floor',                     true, 'RESTAURANT'),
  (gen_random_uuid(), 'BARTENDER', 'Šanker',     'Takes bar orders and payments',                   true, 'RESTAURANT'),
  (gen_random_uuid(), 'MANAGER',   'Menadžer',   'Runs the restaurant day to day',                  true, 'RESTAURANT'),
  (gen_random_uuid(), 'OWNER',     'Vlasnik',    'Owns the restaurant',                             true, 'RESTAURANT'),
  (gen_random_uuid(), 'ADMIN',     'Administrator', 'Platform administrator',                       true, 'GLOBAL');

-- Roles are bundles of permissions. Grants are written as (role, permission) pairs so the
-- mapping is readable in one place and diffable in review.
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM role r
JOIN LATERAL (VALUES
  ('CUSTOMER',  'restaurant:read'),
  ('CUSTOMER',  'schedule:read'),
  ('CUSTOMER',  'menu:read'),
  ('CUSTOMER',  'reservation:create'),
  ('CUSTOMER',  'reservation:read'),
  ('CUSTOMER',  'reservation:cancel'),

  ('SERVER',    'restaurant:read'),
  ('SERVER',    'schedule:read'),
  ('SERVER',    'menu:read'),
  ('SERVER',    'reservation:read'),
  ('SERVER',    'reservation:modify'),
  ('SERVER',    'reservation:seat'),
  ('SERVER',    'order:create'),
  ('SERVER',    'order:modify'),
  ('SERVER',    'payment:take'),
  ('SERVER',    'receipt:issue'),

  ('HOST',      'restaurant:read'),
  ('HOST',      'schedule:read'),
  ('HOST',      'schedule:write:today'),
  ('HOST',      'menu:read'),
  ('HOST',      'table:manage'),
  ('HOST',      'reservation:read'),
  ('HOST',      'reservation:create'),
  ('HOST',      'reservation:modify'),
  ('HOST',      'reservation:cancel'),
  ('HOST',      'reservation:seat'),
  ('HOST',      'reservation:assign'),

  ('BARTENDER', 'restaurant:read'),
  ('BARTENDER', 'menu:read'),
  ('BARTENDER', 'order:create'),
  ('BARTENDER', 'order:modify'),
  ('BARTENDER', 'payment:take'),
  ('BARTENDER', 'receipt:issue'),

  ('MANAGER',   'restaurant:read'),
  ('MANAGER',   'table:manage'),
  ('MANAGER',   'schedule:read'),
  ('MANAGER',   'schedule:write:template'),
  ('MANAGER',   'schedule:write:today'),
  ('MANAGER',   'schedule:override:future'),
  ('MANAGER',   'reservation:read'),
  ('MANAGER',   'reservation:create'),
  ('MANAGER',   'reservation:modify'),
  ('MANAGER',   'reservation:cancel'),
  ('MANAGER',   'reservation:seat'),
  ('MANAGER',   'reservation:assign'),
  ('MANAGER',   'reservation:override'),
  ('MANAGER',   'staff:read'),
  ('MANAGER',   'staff:manage'),
  ('MANAGER',   'shift:manage'),
  ('MANAGER',   'assignment:manage'),
  ('MANAGER',   'menu:read'),
  ('MANAGER',   'menu:manage'),
  ('MANAGER',   'price:manage'),
  ('MANAGER',   'order:create'),
  ('MANAGER',   'order:modify'),
  ('MANAGER',   'order:void'),
  ('MANAGER',   'discount:apply'),
  ('MANAGER',   'bill:split'),
  ('MANAGER',   'payment:take'),
  ('MANAGER',   'receipt:issue'),
  ('MANAGER',   'receipt:reprint'),
  ('MANAGER',   'timeline:read'),

  ('ADMIN',     '*')
) AS grant_pair(role_key, permission_key) ON grant_pair.role_key = r.key
JOIN permission p ON p.key = grant_pair.permission_key;

-- The owner holds every permission except the platform-wide wildcard.
INSERT INTO role_permission (role_id, permission_id)
SELECT r.id, p.id
FROM role r
CROSS JOIN permission p
WHERE r.key = 'OWNER' AND p.key <> '*';
