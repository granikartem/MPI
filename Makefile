# Корневой Makefile — тонкие обёртки над scripts/run-tests.sh.
# Справка: make help · подробности и ограничения: docs/TestScripts.md
#
# Переменные окружения передаются как обычно: make e2e E2E_WORKERS=4
# Доп. аргументы команд: ARGS="--info" (см. docs/TestScripts.md).

SHELL := /bin/bash
.DEFAULT_GOAL := help

.PHONY: help up down status unit integration backend-ui backend e2e e2e-desktop e2e-mobile e2e-uc e2e-install walkthrough load-smoke fast full report clean-reports \
	test-protocols test-db test-functional test-cycle test-ui test-performance test-load test-stress test-integration test-security test-recovery test-configuration test-helios test-all test-single

help: ## Справка по целям, командам и переменным (цель по умолчанию)
	@./scripts/run-tests.sh help

up: ## Поднять стенд docker compose (если ещё не поднят) и дождаться health
	@./scripts/run-tests.sh up

down: ## Остановить compose-стенд (volumes сохраняются; хост-процессы не трогает)
	@./scripts/run-tests.sh down

status: ## Проверить стенд: frontend, /api/health, контейнеры (код 0 — готов)
	@./scripts/run-tests.sh status

unit: ## Быстрые модульные тесты backend: 30 классов, 314 тестов, ~20 с (без integration/UI)
	@./scripts/run-tests.sh unit $(ARGS)

integration: ## Интеграционные тесты backend (Testcontainers), долго
	@./scripts/run-tests.sh integration $(ARGS)

backend-ui: ## Только Selenium UI-тесты (Chromium + frontend/node_modules)
	@./scripts/run-tests.sh backend-ui $(ARGS)

backend: ## Полный ./gradlew test: unit + integration + UI (долго, 10+ мин)
	@./scripts/run-tests.sh backend $(ARGS)

e2e: ## Playwright: все 98 тестов (34 UC × desktop/mobile) + walkthrough
	@./scripts/run-tests.sh e2e $(ARGS)

e2e-desktop: ## Playwright: только desktop 1024×768 (49 тестов)
	@./scripts/run-tests.sh e2e:desktop $(ARGS)

e2e-mobile: ## Playwright: только mobile Pip-Boy 512×256 (49 тестов)
	@./scripts/run-tests.sh e2e:mobile $(ARGS)

e2e-uc: ## Один UC: make e2e-uc UC="UC-7"
	@if [ -z "$(UC)" ]; then echo 'Укажите UC: make e2e-uc UC="UC-7"' >&2; exit 2; fi
	@./scripts/run-tests.sh e2e:uc "$(UC)" $(ARGS)

e2e-install: ## Установить node_modules (npm ci) и Chromium для Playwright
	@./scripts/run-tests.sh e2e:install

walkthrough: ## Собрать галерею шагов tests/e2e/walkthrough/index.html
	@./scripts/run-tests.sh walkthrough

load-smoke: ## Короткий k6-смоук: seed + nominal SHORT=1 SCALE=0.05 (~3–5 мин)
	@./scripts/run-tests.sh load-smoke $(ARGS)

# ---------------------------------------------------------------- виды тестирования (TestPlan 5.2.1–5.2.12)
# Скрипты: scripts/tests/<вид>.sh · описание и результаты: docs/TestTypes.md, docs/TestRuns.md

test-db: ## 5.2.1 БД: DB-01 + tests/db/* (PostgreSQL, MongoDB, транзакции)
	@./scripts/tests/db.sh $(ARGS)

test-functional: ## 5.2.2 функциональные модульные тесты
	@./scripts/tests/functional.sh $(ARGS)

test-cycle: ## 5.2.3 бизнес-цикл (CaravanCycleTest)
	@./scripts/tests/business-cycle.sh $(ARGS)

test-ui: ## 5.2.4 интерфейс: Selenium + Playwright E2E (desktop+mobile)
	@./scripts/tests/ui.sh $(ARGS)

test-performance: ## 5.2.5 производительность: k6 performance.js (короткий режим; LOAD_FULL=1 — полный)
	@./scripts/tests/performance.sh $(ARGS)

test-load: ## 5.2.6 нагрузочное: k6 nominal.js (короткий режим; LOAD_FULL=1 — полный)
	@./scripts/tests/load.sh $(ARGS)

test-stress: ## 5.2.7 стресс: k6 stress.js (короткий режим; LOAD_FULL=1 — полный)
	@./scripts/tests/stress.sh $(ARGS)

test-integration: ## 5.2.8 интеграционные тесты com.karavany.integration.*
	@./scripts/tests/integration.sh $(ARGS)

test-security: ## 5.2.9 безопасность: security.* + spotbugsMain + npm audit
	@./scripts/tests/security.sh $(ARGS)

test-recovery: ## 5.2.10 отказы и восстановление (авто): AuditDegradationTest + PostgresOutageTest
	@./scripts/tests/recovery.sh $(ARGS)

test-configuration: ## 5.2.11 конфигурационное: ClientConfigMatrixTest + MongoTimeoutConfigTest
	@./scripts/tests/configuration.sh $(ARGS)

test-helios: ## 5.2.12 только на Гелиосе — локально печатает инструкцию, ничего не запускает
	@./scripts/tests/helios.sh

test-all: ## все локальные виды 5.2.1–5.2.11 подряд (5.2.12 Гелиос не запускается)
	@./scripts/tests/run-all.sh $(ARGS)

test-single: ## один backend-тест: make test-single TEST=com.karavany.cycle.CaravanCycleTest
	@if [ -z "$(TEST)" ]; then echo 'Укажите тест: make test-single TEST=com.karavany.cycle.CaravanCycleTest' >&2; exit 2; fi
	@./scripts/tests/single.sh "$(TEST)" $(ARGS)

test-protocols: ## пересобрать протоколы 7.4.1–7.4.12 (docs/protocols/) по последнему прогону
	@./scripts/tests/protocols.sh $(ARGS)

fast: ## Быстро: unit + e2e последовательно (~1,5–2 мин)
	@./scripts/run-tests.sh fast

full: ## Полный набор: backend + e2e + load-smoke (долго)
	@./scripts/run-tests.sh full

report: ## Пути отчётов; make report OPEN=1 — открыть HTML-отчёт Playwright
	@REPORT_OPEN="$(OPEN)" ./scripts/run-tests.sh report

clean-reports: ## Удалить сгенерированные отчёты и артефакты
	@./scripts/run-tests.sh clean-reports
