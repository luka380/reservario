-- Local development bootstrap. This file only ever seeds a throwaway container;
-- real environments override the password with POSTGRES_APP_PASSWORD.
CREATE ROLE reservario_app LOGIN PASSWORD 'reservario';

CREATE DATABASE reservario_identity     OWNER reservario_app;
CREATE DATABASE reservario_restaurant   OWNER reservario_app;
CREATE DATABASE reservario_reservation  OWNER reservario_app;
CREATE DATABASE reservario_ordering     OWNER reservario_app;
CREATE DATABASE reservario_timeline     OWNER reservario_app;
CREATE DATABASE reservario_notification OWNER reservario_app;
