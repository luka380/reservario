# Thin wrappers. The scripts do the work, so they stay usable without make.

.PHONY: demo fresh reset build test e2e down logs

## demo: bring the whole stack up, seed it, and print where to look
demo:
	@./scripts/demo.sh

## fresh: the same, but throw the databases away first
fresh:
	@./scripts/demo.sh --fresh

## reset: settle and close every open table, so a demo starts from a clean room
reset:
	@./scripts/demo.sh --reset

## build: compile everything and run the unit tests and linters
build:
	@./gradlew build
	@cd web && npm run build

## test: every test — unit, integration against real containers, and end to end
test:
	@./gradlew test integrationTest
	@cd web && npm test
	@cd web && npx playwright test

## e2e: just the browser flows, against whatever is already running
e2e:
	@cd web && npx playwright test

## down: stop everything, keeping the data
down:
	@docker compose -f deploy/docker-compose.yml --profile services down

## logs: follow one service, e.g. make logs S=reservation-service
logs:
	@docker compose -f deploy/docker-compose.yml logs -f $(or $(S),api-gateway)
