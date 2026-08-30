CREATE TABLE tax_rate (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    name          text NOT NULL,              -- 'PDV 20%', 'PDV 10%'
    percent       numeric(5, 2) NOT NULL CHECK (percent >= 0 AND percent <= 100),
    is_default    boolean NOT NULL DEFAULT false,
    UNIQUE (restaurant_id, name)
);

CREATE TABLE menu (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    name          text NOT NULL,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('DRAFT', 'ACTIVE', 'ARCHIVED')),
    UNIQUE (restaurant_id, name)
);

CREATE TABLE menu_section (
    id            uuid PRIMARY KEY,
    menu_id       uuid NOT NULL REFERENCES menu (id) ON DELETE CASCADE,
    name          text NOT NULL,
    display_order int  NOT NULL DEFAULT 0
);
CREATE INDEX ix_section_menu ON menu_section (menu_id);

CREATE TABLE menu_item (
    id            uuid PRIMARY KEY,
    section_id    uuid NOT NULL REFERENCES menu_section (id),
    restaurant_id uuid NOT NULL,
    sku           text,
    name          text NOT NULL,
    description   text,
    tax_rate_id   uuid REFERENCES tax_rate (id),
    allergens     text[] NOT NULL DEFAULT '{}',
    tags          text[] NOT NULL DEFAULT '{}',   -- 'posno', 'vegetarijansko'
    prep_station  text CHECK (prep_station IN ('KITCHEN', 'BAR', 'DESSERT')),
    available     boolean NOT NULL DEFAULT true,
    display_order int  NOT NULL DEFAULT 0,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'RETIRED')),
    UNIQUE (restaurant_id, sku)
);
CREATE INDEX ix_item_section ON menu_item (section_id) WHERE status = 'ACTIVE';

-- Several lists can be in force at once: the regular one, a lunch menu, a happy hour.
-- The highest priority whose window contains the moment wins.
CREATE TABLE price_list (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    name          text NOT NULL,
    priority      int  NOT NULL DEFAULT 0,
    active_from   date,
    active_to     date,
    status        text NOT NULL DEFAULT 'ACTIVE' CHECK (status IN ('ACTIVE', 'ARCHIVED')),
    UNIQUE (restaurant_id, name)
);

-- Prices are versioned rather than overwritten. Raising the price of a burger tomorrow must
-- not change what yesterday's receipt says it cost.
CREATE TABLE menu_item_price (
    id            uuid PRIMARY KEY,
    menu_item_id  uuid NOT NULL REFERENCES menu_item (id),
    price_list_id uuid NOT NULL REFERENCES price_list (id),
    amount        numeric(12, 2) NOT NULL CHECK (amount >= 0),
    currency      char(3) NOT NULL DEFAULT 'RSD',
    valid_from    timestamptz NOT NULL DEFAULT now(),
    valid_to      timestamptz,
    CONSTRAINT ck_price_window CHECK (valid_to IS NULL OR valid_to > valid_from)
);
CREATE INDEX ix_price_lookup ON menu_item_price (menu_item_id, price_list_id, valid_from DESC);

CREATE TABLE modifier_group (
    id            uuid PRIMARY KEY,
    restaurant_id uuid NOT NULL,
    name          text NOT NULL,
    min_select    int  NOT NULL DEFAULT 0,
    max_select    int  NOT NULL DEFAULT 1,
    CONSTRAINT ck_select_bounds CHECK (max_select >= min_select AND min_select >= 0)
);

CREATE TABLE modifier_option (
    id            uuid PRIMARY KEY,
    group_id      uuid NOT NULL REFERENCES modifier_group (id) ON DELETE CASCADE,
    name          text NOT NULL,
    price_delta   numeric(12, 2) NOT NULL DEFAULT 0,
    display_order int NOT NULL DEFAULT 0
);
CREATE INDEX ix_option_group ON modifier_option (group_id);

CREATE TABLE menu_item_modifier_group (
    menu_item_id uuid NOT NULL REFERENCES menu_item (id) ON DELETE CASCADE,
    group_id     uuid NOT NULL REFERENCES modifier_group (id),
    required     boolean NOT NULL DEFAULT false,
    PRIMARY KEY (menu_item_id, group_id)
);
