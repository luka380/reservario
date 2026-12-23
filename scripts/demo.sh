#!/usr/bin/env bash
#
# From a clone to a running, populated Reservario.
#
# Everything here waits for the thing it needs rather than sleeping and hoping: a compose
# stack that is "up" is not the same as a stack that is ready, and a seed that runs against
# a half-started service fails in ways that look like bugs in the code.
#
#   ./scripts/demo.sh            bring it up, seed it, print the logins
#   ./scripts/demo.sh --fresh    throw the databases away first
#   ./scripts/demo.sh --reset    just settle the open tables
#
set -euo pipefail

cd "$(dirname "$0")/.."
COMPOSE="docker compose -f deploy/docker-compose.yml"
GATEWAY="${GATEWAY:-http://localhost:8080}"
WEB_PORT="${WEB_PORT:-5173}"

bold() { printf '\033[1m%s\033[0m\n' "$1"; }
step() { printf '\n\033[1m▸ %s\033[0m\n' "$1"; }
fail() { printf '\033[31m✗ %s\033[0m\n' "$1" >&2; exit 1; }

command -v docker >/dev/null || fail "Docker is required."
docker info >/dev/null 2>&1 || fail "Docker is installed but not running."
command -v node >/dev/null || fail "Node is required (for the seed and the web client)."

ENV_FILE=deploy/.env

# Every checkout gets secrets of its own, written once and never printed. Nothing in the
# repository can start the stack by itself, so there is no shared default to forget about.
if [ ! -f "$ENV_FILE" ]; then
  # Postgres keeps the password it was created with. New secrets beside an old volume would
  # fail much later, as six services that cannot log in, so say it here instead.
  volume="${COMPOSE_PROJECT_NAME:-reservario}_pgdata"
  if [ "${1:-}" != "--fresh" ] && docker volume inspect "$volume" >/dev/null 2>&1; then
    fail "$ENV_FILE is missing, but the volume $volume was created with an earlier one.
  Restore that file, or run ./scripts/demo.sh --fresh to delete the demo data and start over."
  fi
  step "Writing $ENV_FILE with new random secrets"
  # Node rather than openssl: this script already needs it. 077 keeps the file private.
  (umask 077 && node -e '
    const { readFileSync, writeFileSync } = require("node:fs")
    const { randomBytes } = require("node:crypto")
    const example = readFileSync("deploy/.env.example", "utf8")
    writeFileSync(process.argv[1], example.replace(/=replace-me$/gm, () => "=" + randomBytes(32).toString("hex")))
  ' "$ENV_FILE")
  echo "  git ignores it; keep it as long as you keep the data"
fi

case "${1:-}" in
  --fresh)
    step "Removing the existing stack and its data"
    # The one destructive path, and it is opt-in: -v takes the databases with it.
    $COMPOSE --profile services down -v
    ;;
  --reset)
    step "Settling and closing open tables"
    node deploy/seed/reset.mjs --api "$GATEWAY/api"
    exit 0
    ;;
esac

step "Building the images, one at a time"
# One `build` invocation per service, deliberately.
#
# Each image runs a full Gradle build inside the container, and BuildKit will happily run
# seven of those at once — which exhausts the Docker VM's memory, gets the containers
# OOM-killed, and on this machine took the daemon down with it. COMPOSE_PARALLEL_LIMIT does
# not help: it bounds Compose's own operations, not BuildKit's. A loop does.
#
# Slower, and it finishes.
for service in identity-service restaurant-service reservation-service ordering-service \
               timeline-service notification-service api-gateway; do
  printf '  %s' "$service"
  $COMPOSE build "$service" >"/tmp/reservario-build-$service.log" 2>&1 \
    || { echo; tail -25 "/tmp/reservario-build-$service.log"; fail "$service did not build"; }
  echo " ✓"
done

step "Starting the stack"
$COMPOSE --profile services up -d --remove-orphans

step "Waiting for every service to report healthy"
# Compose's own dependency conditions get the services up in order; this waits for the last
# of them, so the seed never races a service that is still migrating.
deadline=$(( $(date +%s) + 420 ))
while :; do
  # `|| true` because grep exits 1 when it matches nothing — which here means *everything is
  # healthy*, the one case this loop exists to detect. Under `pipefail` that killed the
  # script at the exact moment it succeeded.
  unhealthy=$($COMPOSE ps --format '{{.Service}} {{.Status}}' \
    | { grep -Ev 'healthy|mailpit' || true; } | awk '{print $1}' | tr '\n' ' ')
  [ -z "$unhealthy" ] && break
  [ "$(date +%s)" -gt "$deadline" ] && fail "still not healthy after 7 minutes: $unhealthy"
  printf '  waiting for: %s\r' "$unhealthy"
  sleep 5
done
printf '  every service is healthy%*s\n' 40 ''

step "Seeding a restaurant worth demonstrating"
# Idempotent: run it as often as you like. It creates the room, the schedule, the menu and
# the staff, books tonight, and then *lives* three lunch tables through to their receipts so
# the timeline has an evening in it rather than nothing.
node deploy/seed/seed.mjs --api "$GATEWAY/api"

step "Installing the web client"
if [ ! -d web/node_modules ]; then
  (cd web && npm ci --silent)
fi

bold ""
bold "Reservario is up."
echo "  API          $GATEWAY/api        (health: $GATEWAY/actuator/health)"
echo "  Mail         http://localhost:8025   (every notification lands here)"
echo "  Web          http://localhost:$WEB_PORT   — start it with:"
echo ""
echo "      cd web && npm run dev"
echo ""
bold "Where to look"
echo "  /                      the guest site — search, then book a table"
echo "  /sala/tri-sesira       the floor, live over SSE (sign in as the host)"
echo "  /uprava/tri-sesira     management (sign in as the manager or owner)"
echo ""
echo "The demo script is docs/PRESENTATION.md."
