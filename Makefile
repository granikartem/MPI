# Корневой Makefile — тонкие обёртки над scripts/run-tests.sh.
# Справка: make help · подробности и ограничения: docs/TestScripts.md
#
# Переменные окружения передаются как обычно: make e2e E2E_WORKERS=4
# Доп. аргументы команд: ARGS="--info" (см. docs/TestScripts.md).

SHELL := /bin/bash
.DEFAULT_GOAL := help

.PHONY: help up down status unit integration backend-ui backend e2e e2e-desktop e2e-mobile e2e-uc e2e-install walkthrough load-smoke fast full report clean-reports

help: ## Справка по целям, командам и переменным (цель по умолчанию)
	@./scripts/run-tests.sh help

up: ## Поднять стенд docker compose (если ещё не поднят) и дождаться health
	@./scripts/run-tests.sh up

down: ## Остановить compose-стенд (volumes сохраняются; хост-процессы не трогает)
	@./scripts/run-tests.sh down

status: ## Проверить стенд: frontend, /api/health, контейнеры (код 0 — готов)
	@./scripts/run-tests.sh status

unit: ## Быстрые модульные тесты backend: 29 классов, ~20 с (без integration/UI)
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

fast: ## Быстро: unit + e2e последовательно (~1,5–2 мин)
	@./scripts/run-tests.sh fast

full: ## Полный набор: backend + e2e + load-smoke (долго)
	@./scripts/run-tests.sh full

report: ## Пути отчётов; make report OPEN=1 — открыть HTML-отчёт Playwright
	@REPORT_OPEN="$(OPEN)" ./scripts/run-tests.sh report

clean-reports: ## Удалить сгенерированные отчёты и артефакты
	@./scripts/run-tests.sh clean-reports
