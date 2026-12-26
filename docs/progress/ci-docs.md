# ci-docs

Branch: e0/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| CI workflow | done | see git log | - |
| Dependabot + PR template | done | see git log | - |
| ADRs | done | see git log | - |
| README | done | see git log | - |

## Decisions
- Commit trailer follows the session attribution reminder (Claude Sonnet 5.5) — it supersedes the contract's trailer.

## Problems
- none

## E1

Branch: e1/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| CI smoke job | done | see git log | - |
| ADR 0002 | done | see git log | - |
| README API section, roadmap | done | see git log | - |

### Decisions
- Smoke job uses `--profile app` for logs and teardown too, so the app container is included.

### Problems
- none

## E2

Branch: e2/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| CI smoke job (app + sink profiles) | done | see git log | - |
| ADR 0003 | done | see git log | - |
| README delivery docs, roadmap | done | see git log | - |

### Decisions
- Added the attempts endpoint to the README API table.

### Problems
- none

## E3

Branch: e3/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| CI smoke fast-retry env | done | see git log | - |
| ADR 0004 + ADR 0001 pointer | done | see git log | - |
| README updates | done | see git log | - |

### Decisions
- Wrote the retry env vars in the Start stack step only, as the contract says.

### Problems
- none

## E4

Branch: e4/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Dependabot major-version ignores | done | see git log | - |
| ADR 0005 | done | see git log | - |
| README security docs, roadmap | done | see git log | - |

### Decisions
- Python verifier was tested against an openssl-computed signature (valid, tampered body, expired timestamp).
- Health curl in the README stays without a key, since it is a public path.

### Problems
- none

## E5

Branch: e5/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| alerts.yml (6 alerts, promtool OK) | done | see git log | - |
| Six runbooks | done | see git log | - |
| CI job observability-config | done | see git log | - |
| ADR 0006, README section, roadmap | done | see git log | - |

### Decisions
- `check config` mounts `observability/prometheus` at `/etc/prometheus` (read-only) so `rule_files: /etc/prometheus/alerts.yml` resolves; no `--syntax-only`. Tested against a stand-in prometheus.yml; the real one comes from local-infra.
- Dashboard step fails if no `*.json` exists.
- Runbooks note E6 replay as not yet available.

### Problems
- none

## E6

Branch: e6/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| ADR 0007 | done | see git log | - |
| README Admin & replay, keys, roadmap | done | see git log | - |
| Runbook updates | done | see git log | - |

### Decisions
- Runbooks use `$ADMIN_KEY` for the admin key; the README uses `$HOOKRELAY_ADMIN_API_KEY`.
- Dev admin key value in README examples is the dev-only value (key part of the contract default).

### Problems
- none

## E7

Branch: e7/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| release.yml, image-scan job | done | see git log | - |
| CHANGELOG, ADR 0008, deployment guide, RateLimiting runbook | done | see git log | - |
| README (Limits, Retention, Releases, roadmap, Future work) | done | see git log | - |

### Decisions
- Release notes extracted with awk from the `## [<version>]` heading to the next `## [` heading; tested locally (53 lines for 0.1.0); the job fails if empty.
- Version check uses sed on the `version = "..."` line of build.gradle.kts.
- CHANGELOG dated 2026-12-14.
- Runbook metric names assume `hookrelay_events_ingested_total` exists (E5).

### Problems
- actionlint (rhysd/actionlint via Docker) passes with exit 0 on both workflows; YAML parses.
- Deployment guide and README config names for retention/limits follow the E7 contract; not verified against the app code (built in parallel).

## E8

Branch: e8/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| .trivyignore, ADR-008 addendum, ADR-009, ADR-001 line | done | see git log | - |
| dependabot, README, CHANGELOG, operations docs | done | see git log | - |

### Decisions
- Operations docs and runbooks have no Boot, Tomcat or Jackson version mentions; unchanged.
- ADR-009 dated 2026-12-15.

### Problems
- none

## E9

Branch: e9/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| CI step Key rotation drill | done | see git log | - |
| ADR-010, ADR-005 addendum, runbook | done | see git log | - |
| deployment guide, README, CHANGELOG | done | see git log | - |

### Decisions
- Job timeout unchanged; drill duration not measured (needs the app branch).
- Docs follow E9.md §2-§3.4; not verified against the app code (built in parallel).
- ADR-010 dated 2026-12-16.

### Problems
- none

## E10

Branch: e10/ci-docs

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| CI step API keys check | done | see git log | - |
| ADR-011, ADR-005 addendum, runbook | done | see git log | - |
| deployment guide, README, CHANGELOG | done | see git log | - |

### Decisions
- Docs follow E10.md §2-§3.10; not verified against the app code (built in parallel).
- ADR-011 dated 2026-12-18. Job timeout unchanged; step duration not measured.

### Problems
- none
