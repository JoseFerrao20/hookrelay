# hookrelay: progress

Single source of truth for the coordinator. Sub-agents do **not** edit this file;
they write their status to `docs/progress/<agent-name>.md`.

## E0 — Foundations (PR https://github.com/JoseFerrao20/hookrelay/pull/1, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. PROGRESS.md | coordinator | main | done | - | - |
| 1. Contract (docs/CONTRACT.md) | coordinator | main | done | 2ddecfc | - |
| 1b. Sub-agent definitions (.claude/agents/) | coordinator | main | done | f35a92a | - |
| 2a. Spring Boot skeleton | app-skeleton | e0/app-skeleton | done | 09754eb | - |
| 2b. Local infra (compose, Dockerfile) | local-infra | e0/local-infra | done | 2abe5df | - (Dockerfile verified in integration + CI) |
| 2c. CI + docs (workflow, README, ADR-001) | ci-docs | e0/ci-docs | done | 992584b | - |
| 3. Integration (feature/e0) | coordinator | feature/e0 | done | 5ab82dc | - |
| 4. PR "E0 — Foundations" | coordinator | feature/e0 | done | 198e62b | Owner review of https://github.com/JoseFerrao20/hookrelay/pull/1 (CI green) |

## E1 — Endpoints & data model (PR https://github.com/JoseFerrao20/hookrelay/pull/9, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E0 (PR #1) | coordinator | main | done | 80711e2 | - |
| 1. E1 contract (docs/contracts/E1.md) | coordinator | main | done | b7f0702 | - |
| 2a. Domain, persistence and REST API | app-skeleton | e1/app-skeleton | done | c1aa03d | - |
| 2b. Smoke test script + Makefile targets | local-infra | e1/local-infra | done | 5456d7d | Run against real API in integration (tested vs mock only) |
| 2c. ADR-002, README API docs, CI smoke job | ci-docs | e1/ci-docs | done | bfbef4e | Smoke job validated by CI on the PR |
| 3. Integration (feature/e1) | coordinator | feature/e1 | done | bd012e4 | - |
| 4. PR "E1 — Endpoints & data model" | coordinator | feature/e1 | done | c43994c | Owner review/merge of https://github.com/JoseFerrao20/hookrelay/pull/9 (CI green: build + smoke) |

## E2 — Delivery pipeline (PR https://github.com/JoseFerrao20/hookrelay/pull/10, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E1 (PR #9) | coordinator | main | done | 7472979 | - |
| 1. E2 contract (docs/contracts/E2.md) | coordinator | main | done | 30ed16c | - |
| 2a. Dispatcher, worker, HTTP sender, attempts API | app-skeleton | e2/app-skeleton | done | 7b378da | - (deviation: publish after lease commit) |
| 2b. Webhook sink + E2 smoke test | local-infra | e2/local-infra | done | 8d543db | Run smoke against real app in integration (mock only so far) |
| 2c. ADR-003, README, CI smoke with sink | ci-docs | e2/ci-docs | done | 0d30fde | Validated by CI on the PR |
| 3. Integration (feature/e2) | coordinator | feature/e2 | done | 03ccd5a | - |
| 4. PR "E2 — Delivery pipeline" | coordinator | feature/e2 | done | ddabf67 | Owner review/merge of https://github.com/JoseFerrao20/hookrelay/pull/10 (CI green: build + smoke) |

## E3 — Retries, backoff & DLQ (PR https://github.com/JoseFerrao20/hookrelay/pull/11, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E2 (PR #10) | coordinator | main | done | a89e6d9 | - |
| 1. E3 contract (docs/contracts/E3.md) | coordinator | main | done | cf8da25 | - |
| 2a. Retry policy, rescheduling, DEAD, DLQ topology | app-skeleton | e3/app-skeleton | done | 032df91 | - |
| 2b. Sink flaky/status routes, fast-retry env, E3 smoke | local-infra | e3/local-infra | done | ddae424 | Run smoke against real app in integration (mock only so far) |
| 2c. ADR-004, README, CI fast-retry env | ci-docs | e3/ci-docs | done | b29de43 | Validated by CI on the PR |
| 3. Integration (feature/e3) | coordinator | feature/e3 | done | 85c0113 | - |
| 4. PR "E3 — Retries, backoff & DLQ" | coordinator | feature/e3 | done | 15a4a29 | Owner review/merge of https://github.com/JoseFerrao20/hookrelay/pull/11 (CI green: build + smoke) |

## E4 — Signing & security (PR https://github.com/JoseFerrao20/hookrelay/pull/16, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E3 (PR #11) | coordinator | main | done | 12936fb | - |
| 1. E4 contract (docs/contracts/E4.md) | coordinator | main | done | 901366b | - |
| 2a. Signing, rotation, encryption, SSRF, API keys | app-skeleton | e4/app-skeleton | done | bdf0568 | - |
| 2b. Security env in compose, E4 smoke (auth, signature, rotation, SSRF) | local-infra | e4/local-infra | done | 0e8f414 | Run smoke against real app in integration (mock only so far) |
| 2c. ADR-005, README security + verification guide, Dependabot majors | ci-docs | e4/ci-docs | done | f6b6bfc | Verify README signature guide in integration |
| 3. Integration (feature/e4) | coordinator | feature/e4 | done | 4518231 | - |
| 4. PR "E4 — Signing & security" | coordinator | feature/e4 | done | ea490b7 | Owner review/merge of https://github.com/JoseFerrao20/hookrelay/pull/16 (CI green: build + smoke) |

## E5 — Observability (PR https://github.com/JoseFerrao20/hookrelay/pull/21, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E4 (PR #16) | coordinator | main | done | a257abd | - |
| 1. E5 contract (docs/contracts/E5.md) | coordinator | main | done | 3456a16 | - |
| 2a. Metrics, sampler, structured logs, request id, tracing | app-skeleton | e5/app-skeleton | done | 7e8562b | - (deviation: _created suffix, fix in integration) |
| 2b. Observability compose profile, Prometheus/Grafana/Jaeger, smoke | local-infra | e5/local-infra | done | 493a0a6 | Run smoke + up-obs + obs-check against real app in integration |
| 2c. Alert rules, runbooks, ADR-006, README, CI promtool | ci-docs | e5/ci-docs | done | c0ceb37 | Validate promtool config against real prometheus.yml in integration |
| 3. Integration (feature/e5) | coordinator | feature/e5 | done | aa93fdd | - |
| 4. PR "E5 — Observability" | coordinator | feature/e5 | done | 83906e6 | Owner review/merge of https://github.com/JoseFerrao20/hookrelay/pull/21 (CI green: build + smoke + observability-config) |

Dependabot: #15, #12, #13, #17 and #3 (majors conflicting with the contract) closed at the owner's request on 2026-12-14. Reviewed and squash-merged at the owner's request on 2026-12-15, in order: #20 (Gradle wrapper 8.14.9), #14 (Spotless 8.12.0), #19 (springdoc 2.10.1), #5 (checkout v7), #4 (setup-java v6, after a Dependabot rebase), #2 (upload-artifact v7), #18 (gradle/actions v5). #7 was closed by Dependabot as superseded by #18. No Dependabot PRs remain open.

## E6 — Admin & replay (PR https://github.com/JoseFerrao20/hookrelay/pull/22, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E5 (PR #21) | coordinator | main | done | a2a6735 | - |
| 1. E6 contract (docs/contracts/E6.md) | coordinator | main | done | f652165 | - |
| 2a. Retry, replay, recovery, admin role, audit, DLQ ops | app-skeleton | e6/app-skeleton | done | 8a4aea8 | - |
| 2b. Sink control route, admin key env, E6 smoke | local-infra | e6/local-infra | done | ea03c29 | Run full smoke against real app in integration (mock only so far) |
| 2c. ADR-007, README admin section, runbook updates | ci-docs | e6/ci-docs | done | 77ad130 | Check README examples against real API in integration |
| 3. Integration (feature/e6) | coordinator | feature/e6 | done | 0814b1e | - |
| 4. PR "E6 — Admin & replay" | coordinator | feature/e6 | done | dc43111 | Owner review/merge of https://github.com/JoseFerrao20/hookrelay/pull/22 (CI green) |

## E7 — Hardening & release (PR https://github.com/JoseFerrao20/hookrelay/pull/23, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Merge E6 (PR #22) | coordinator | main | done | b1d2b7f | - |
| 1. E7 contract (docs/contracts/E7.md) | coordinator | main | done | 78370bd | - |
| 2a. Rate/payload limits, fairness, retention, shutdown, health details, version | app-skeleton | e7/app-skeleton | done | 9408320 | - |
| 2b. Slim jlink image, k6 load test, compose env | local-infra | e7/local-infra | done | 1bec2c7 | Fix k6 teardown draining; run E7 smoke + baseline in integration |
| 2c. Release workflow, Trivy, CHANGELOG, ADR-008, ops guide, README | ci-docs | e7/ci-docs | done | 8265b81 | Check documented limit/retention property names against src in integration |
| 3. Integration (feature/e7) | coordinator | feature/e7 | done | 96f69bc | - |
| 4. PR "E7 — Hardening & release" | coordinator | feature/e7 | done | f6182fd | Merged on green CI (build, smoke, observability-config, image-scan) |
| 5. Tag v0.1.0 + release | owner + coordinator | main | done | 58cce07 | Released: https://github.com/JoseFerrao20/hookrelay/releases/tag/v0.1.0 (owner published via GitHub UI; release.yml green, ghcr.io/joseferrao20/hookrelay:0.1.0 + latest, digest sha256:58dacc2d…) |

## E8 — Spring Boot 4 migration (PR https://github.com/JoseFerrao20/hookrelay/pull/25, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 0. Dependabot PRs merged (owner request) | coordinator | main | done | 84b34e7 | - |
| 1. E8 contract (docs/contracts/E8.md) | coordinator | main | done | b1fb7d2 | - |
| 2a. Boot 4.2.0 build, Jackson 3, Security 7, Testcontainers 2, wire-format tests | app-skeleton | e8/app-skeleton | done | 27dcdb3 | - (no expected test value changed; 413 title and ProblemDetail type restored in code) |
| 2b. Dockerfile jlink check, image-check script + make target | local-infra | e8/local-infra | done | 4976c37 | - (Boot 4 image verified in integration: 153 MB, same 26 modules) |
| 2c. ADR-009, ADR-008 addendum, .trivyignore cleanup, dependabot, README, CHANGELOG | ci-docs | e8/ci-docs | done | 1bda670 | - (image-scan with empty .trivyignore checked in integration) |
| 3. Integration (feature/e8) | coordinator | feature/e8 | done | 38e8dda | - (fixed: problem detail instance, surrogate escaping, field error order; see E8.md §8) |
| 4. PR "E8 — Spring Boot 4 migration" | coordinator | feature/e8 | done | eaa484a | Merged at the owner's request (CI green: build, smoke, observability-config, image-scan with empty .trivyignore) |
| 5. Release v0.2.0 (version bump, CHANGELOG) | coordinator + owner | main | done | 077f8aa | Released: tag v0.2.0 on 077f8aa (owner, GitHub UI); release.yml run 49787471973 green; ghcr.io/joseferrao20/hookrelay:0.2.0 = :latest (sha256:aa20e9d8…), notes from CHANGELOG. Next: owner picks the next deliverable |

## E9 — Encryption key rotation (PR https://github.com/JoseFerrao20/hookrelay/pull/28, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 1. E9 contract (docs/contracts/E9.md) | coordinator | main | done | 0f83509 | - |
| 2a. Keyring, v2 format, startup check, admin encryption API, gauge, tests | app-skeleton | e9/app-skeleton | done | 3768820 | - (no @Version on Endpoint: concurrent JPA update may write back old ciphertext, still decryptable; re-run reencrypt) |
| 2b. Compose/env vars, key-rotation drill script + make target | local-infra | e9/local-infra | done | 623b1a5 | - (drill not yet run end to end: run it twice against the app branch in integration) |
| 2c. CI drill step, ADR-010, runbook, README, deployment guide, CHANGELOG | ci-docs | e9/ci-docs | done | c3c62d2 | - (names checked against app code in integration) |
| 3. Integration (feature/e9) | coordinator | feature/e9 | done | 302c776 | - (fixed backfill previous_secret clause + runbook notes; build, smoke, drill x2 green; see E9.md §8) |
| 4. PR "E9 — Encryption key rotation" | coordinator | feature/e9 | done | 45b4483 | Merged at the owner's request on green CI (build, smoke + key rotation drill, observability-config, image-scan). Next: owner decides on release 0.3.0 / next deliverable |
| 5. Release v0.3.0 (version bump, CHANGELOG) | coordinator + owner | main | done | 8c14c43 | Released: tag v0.3.0 on 8c14c43 (owner, GitHub UI); release.yml run 49855706277 green; ghcr.io/joseferrao20/hookrelay:0.3.0 = :latest (sha256:a29137d3…), notes from CHANGELOG. Next: owner picks the next deliverable |

## E10 — API keys in the database (PR https://github.com/JoseFerrao20/hookrelay/pull/29, merged)

| Task | Owner | Branch | Status | Last commit | Next action |
|------|-------|--------|--------|-------------|-------------|
| 1. E10 contract (docs/contracts/E10.md) | coordinator | main | done | e56dac1 | - |
| 2a. api_keys table, auth from DB + cache, admin API, audit, gauge, startup check, tests | app-skeleton | e10/app-skeleton | done | 6dfca84 | - (plain JDBC for api_keys; hand-written cache; TestRestTemplate retries 429, rate-limit test uses java.net.http) |
| 2b. Compose/env var, api-keys-check script + make target | local-infra | e10/local-infra | done | ce82139 | - (check not yet run against the app: run smoke + api-keys-check x2 + drill in integration) |
| 2c. CI step, ADR-011, runbook, README, deployment guide, CHANGELOG | ci-docs | e10/ci-docs | done | f50c4c3 | - (docs written from the contract; check names against app code in integration) |
| 3. Integration (feature/e10) | coordinator | feature/e10 | done | 5ce8de1 | - (fixed api-keys-check step 7 actor; build 293 tests, smoke, check x2, drill, 0.3.0 rollback green; see E10.md §8) |
| 4. PR "E10 — API keys in the database" | coordinator | feature/e10 | done | 3d7c2cf | Merged at the owner's request on green CI (build, smoke + drill + API keys check, observability-config, image-scan). Next: owner decides on release 0.4.0 / next deliverable |
| 5. Release v0.4.0 (version bump, CHANGELOG) | coordinator + owner | main | doing | 982d042 | Blocked: CI image-scan on main fails on new CVE-2026-118028 (CRITICAL, tomcat-embed-core 11.0.27, fixed 11.0.29). Dependabot PR #32 (Boot 4.2.1, Tomcat 11.0.30) is green incl. image-scan: owner decides whether to merge it, then green main CI, then tag v0.4.0 |

## Resume protocol

1. Read this file and `docs/progress/*.md`.
2. Run `git status` and `git log --all --oneline -20`.
3. Continue from the "Next action" column. Never redo tasks marked `done`.
