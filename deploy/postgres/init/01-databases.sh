#!/bin/sh
# Creates the role the services connect as, and a database for each of them.
#
# A script rather than SQL because the password comes from POSTGRES_APP_PASSWORD, and a plain
# .sql file cannot read the environment. Runs once, when the data volume is empty: changing
# the variable later does not change the password already stored in the database.
set -eu

: "${POSTGRES_APP_PASSWORD:?POSTGRES_APP_PASSWORD is not set}"

# :'app_password' makes psql quote the value, so any character in it is safe.
psql -v ON_ERROR_STOP=1 -v app_password="$POSTGRES_APP_PASSWORD" \
     --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" <<'SQL'
CREATE ROLE reservario_app LOGIN PASSWORD :'app_password';

CREATE DATABASE reservario_identity     OWNER reservario_app;
CREATE DATABASE reservario_restaurant   OWNER reservario_app;
CREATE DATABASE reservario_reservation  OWNER reservario_app;
CREATE DATABASE reservario_ordering     OWNER reservario_app;
CREATE DATABASE reservario_timeline     OWNER reservario_app;
CREATE DATABASE reservario_notification OWNER reservario_app;
SQL
