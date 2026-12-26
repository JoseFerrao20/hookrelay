# app-skeleton

Branch: e0/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Gradle wrapper + build files | done | see git log | - |
| Application, config, tests | done | see git log | - |
| Dotfiles | done | see git log | - |

## Decisions
- google-java-format pinned to 1.28.0 — works with Spotless 8.11.0 on JDK 21.
- Test uses `@Testcontainers` + `@ServiceConnection` static containers, RANDOM_PORT, asserts `/actuator/health` UP.
- `.gitignore` also ignores `.claude/worktrees/`.
- Commit trailer follows the session attribution (Claude Sonnet 5.5), which overrides the contract's Opus line.

## Problems
- None. `./gradlew build`, `spotlessCheck` and `bootJar` verified locally.

## E1

Branch: e1/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Migration + entities + repositories | done | see git log | - |
| Common errors, pagination, config | done | see git log | - |
| Endpoint feature | done | see git log | - |
| Event + delivery features | done | see git log | - |
| Tests (slices + integration) and cleanup | done | see git log | - |

### Decisions
- `EventTypes` (regex constants) lives in `common` — shared by endpoint and event DTOs.
- `EventService.create` uses a `TransactionTemplate` instead of `@Transactional`: on an idempotency-key race the loser's transaction is aborted by the unique constraint and must re-read the winner in a fresh transaction.
- Payload-is-object check is an `@AssertTrue` on `CreateEventRequest` (error field `payloadObject`).
- `GlobalExceptionHandler` extends `ResponseEntityExceptionHandler`; both `MethodArgumentNotValidException` and `HandlerMethodValidationException` (raised when a method has constrained params like the `Idempotency-Key` header) yield the `errors` array.
- Delivery filters use `JpaSpecificationExecutor` (avoids Postgres null-parameter typing issues).
- `PATCH` cannot clear `description` (null = unchanged, per contract).
- Idempotent replay compares payloads with Jackson `JsonNode.equals` (key order irrelevant, `1` vs `1.0` differ).

### Problems
- None. `./gradlew build` green (21 tests incl. Testcontainers, concurrency race test, Spotless).

## E2

Branch: e2/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Progress section | done | see git log | - |
| V2 migration + entities/repositories | done | see git log | - |
| Properties + topology + sender | done | see git log | - |
| Poller + worker + integration tests | done | see git log | - |
| Attempts endpoint + remaining tests | done | see git log | final ./gradlew build |

### Decisions
- Poller leases rows in its own short transaction and publishes (with publisher confirms) AFTER it ends, instead of inside it as contract 2.1 says: a worker can get the message before the poller transaction ends, miss the bumped version and drop it (observed in tests; the row then waits for lease expiry). On publish failure the leases are released best effort, otherwise they expire.
- Lease query is one `UPDATE ... WHERE id IN (SELECT ... FOR UPDATE SKIP LOCKED) RETURNING id, version`, equivalent to select-then-update.
- Claim also loads event and endpoint in the same short transaction; the endpoint disabled/deleted check happens there.
- `CAST(:param AS ...)` on nullable params of the native record update (Postgres null typing).
- Message converter bean is a Jackson2JsonMessageConverter on the app ObjectMapper.

### Problems
- None open.

## E3

Branch: e3/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Progress section | done | see git log | - |
| RetryPolicy + unit tests | done | see git log | - |
| V3 migration + repository changes | done | see git log | - |
| Worker decision + Retry-After + integration tests | done | see git log | - |
| DLQ topology + legacy cleanup + tests | done | see git log | - |

### Decisions
- `RetryPolicy` takes an injectable `DoubleSupplier` random; `RetryPolicy.dead(reason)` is a static helper for blocked (deleted/disabled) endpoints, which skip the HTTP attempt.
- Retry-After parsing lives in `WebhookSender.parseRetryAfter` (package-private, unit-tested in `RetryPolicyTest`); HTTP-date in the past gives zero.
- Legacy queue cleanup is a `SmartInitializingSingleton` bean in `DispatchConfig` (idempotent, logs INFO only when something was deleted).
- Legacy cleanup is tested by declaring the old queue in the test and invoking the bean again, not by pre-declaring before context start.

### Problems
- None. `./gradlew build` green.

## E4

Branch: e4/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Progress section | done | see git log | - |
| API-key auth + shared test setup | done | see git log | - |
| V4 + SecretCipher + backfill | done | see git log | - |
| WebhookSignature + signing in sender | done | see git log | - |
| Rotation endpoint | done | see git log | - |
| SSRF classifier + save-time validation | done | see git log | - |
| HttpClient 5 + send-time resolver + DEAD | done | see git log | - |
| Remaining tests | done | see git log | - |

### Decisions
- Shared test properties live in `src/test/resources/config/application.yml` (merged with, and overriding, the main `application.yml`), so every `@SpringBootTest` gets the API key, encryption key and `allow-private-networks=true`.

- Secrets are decrypted by the worker in the claim transaction and passed to the sender as `List<String>` (current first, previous only while `previous_secret_expires_at > now`); `Endpoint` entities hold ciphertext only and have a constructor taking the id first (the id is the AAD).
- `SecretCipher` lives in `common`; it rejects plaintext (non-`v1:`) values strictly. A worker hitting a not-yet-backfilled row fails that message and the poller redelivers after the lease, which is acceptable because the backfill runs at startup.
- Save-time check failures use a new `FieldValidationException` mapped to the usual `errors[{field,message}]` Problem Details with 400.
- `BlockedDestinationException extends UnknownHostException` is thrown by the resolver; the sender finds it in the cause chain and returns `SendResult.blocked(...)`, so the worker marks the delivery DEAD without retries.
- The API-key filter is not a bean (only runs inside the security chain); `UserDetailsServiceAutoConfiguration` is excluded to avoid the generated password.
- Test MockMvc requests get the key through a `MockMvcBuilderCustomizer` (`TestAuthConfiguration`); WebMvc slice tests import `SecurityConfig` plus it.
- IPv6 forms blocked beyond the contract list: NAT64 `64:ff9b::/96`, 6to4 `2002::/16` and site-local `fec0::/10` when they embed or are internal.

### Problems
- None. `./gradlew build` green.

## E5

Branch: e5/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Progress section | done | see git log | - |
| Deps + prometheus endpoint + counters/timers | done | see git log | - |
| MetricsSampler gauges | done | see git log | - |
| RequestIdFilter + worker MDC + log lines | done | see git log | - |
| Tracing config + observations + no-leak test | done | see git log | - |

### Decisions
- Metrics are recorded through one `HookrelayMetrics` component (package `observability`) that pre-registers every series with a fixed tag set, so all names appear on `/actuator/prometheus` from startup.
- `hookrelay.deliveries.created` is exposed by the Prometheus client library as `hookrelay_deliveries_total`: the library strips the reserved `_created` suffix from counter names. Deviation from E5 §3 (no dashboard panel or alert uses it); noted for the coordinator.
- `completed`, `latency` and the dead-reason counter are recorded after the record update commits and only when `recordResult` updated one row. Attempt counters and the attempt log line are recorded regardless.
- Dead reasons: `endpoint_deleted`/`endpoint_disabled` (claim-time skip), `blocked` (SSRF), `gone` (410), else `exhausted`.
- All series are pre-registered at startup (fixed tag sets) so they appear on `/actuator/prometheus` with value 0.
- The scheduled-tick `ObservationPredicate` also drops the `tasks.scheduled.execution` timer metric.
- Tests: `@SpringBootTest` disables metric export and tracing by default, so the endpoint test sets `management.prometheus.metrics.export.enabled=true`.
- A `Tracer` bean from the OTel bridge exists even with tracing disabled; the "no tracing" test asserts there is no `SpanExporter` bean instead.

### Problems
- None. `./gradlew build` green; live run against compose postgres/rabbitmq showed all series on `/actuator/prometheus` (401 without key, 200 with), ECS JSON logs, and `X-Request-Id` echoed.

## E6

Branch: e6/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Progress section | done | see git log | - |
| V5 + entities + RetryPolicy offset | done | see git log | - |
| Named keys + admin role | done | see git log | - |
| Audit model/service | done | see git log | - |
| Retry, bulk retry, replay, recover | done | see git log | - |
| DLQ admin | done | see git log | - |
| Tests | done | see git log | - |

### Decisions
- Bulk retry, recover and DLQ use SQL/AMQP directly (NamedParameterJdbcTemplate with conditional clauses, avoiding untyped-null binds); one statement each.
- Recover creates deliveries oldest event first (limit takes the oldest); bulk retry takes newest first.
- Dry run reports `requeued`/`created` as 0.
- `DeliveryResponse` gained `replayOf`. `WebhookSender.send` has an overload with `replayOf`; the old signature is kept.
- Key parsing happens in the `SecurityProperties` constructor (fail at startup); error messages never contain keys.
- Admin routes are protected by path (`/api/v1/admin/**` needs ROLE_ADMIN); anonymous still gets 401.
- The `hookrelay.admin.operations` counter is incremented after commit of the audit row (immediately when no transaction).
- DLQ `deadReason`/`firstDeathAt` come from the last `x-death` entry; `unknown` when absent.
- Test config adds admin key `admin:test-admin-key-...`.

### Problems
- The shared Docker daemon stopped mid-run; restarted detached (`setsid nohup dockerd`). `./gradlew build` green afterwards.

## E7

Branch: e7/app-skeleton

| Task | Status (todo/doing/done) | Last commit | Next action |
|------|--------------------------|-------------|-------------|
| Progress section | done | see git log | - |
| Version + buildInfo + shutdown + health details | done | see git log | - |
| Body size limit | done | see git log | - |
| API rate limit | done | see git log | - |
| Fairness lease query | done | see git log | - |
| RetentionJob | done | see git log | - |
| Tests | done | see git log | - |

### Decisions
- Rate limit filter runs inside the security chain right after API key authentication; anonymous requests pass through and get 401. Buckets are keyed by API key name, use the injectable `Clock` bean, and are per instance. `Retry-After` is `ceil((1 - tokens) / rate)`, min 1.
- Body limit filter is a servlet filter ordered right after `RequestIdFilter`, before security (oversized unauthenticated bodies get 413 too). For requests without `Content-Length` it reads at most max+1 bytes into memory and replays them to the controller (bodies are small by contract).
- `hookrelay.api.rate_limited` counters are registered lazily per key name (names come from config); the other new series are pre-registered.
- Retention: each batch (one transaction) takes `pg_try_advisory_xact_lock(7316001)` and deletes up to `batch-size` events (+ deliveries, attempts), `batch-size` purgeable endpoints and `batch-size` audit rows. First scheduled run happens after one interval (initial delay), so tests and startup are unaffected; tests call `RetentionJob.run()` directly.
- Fairness: the inner ranking query is nested in a middle `SELECT ... FOR UPDATE SKIP LOCKED` that repeats the due conditions; `DispatchProperties` gained `perEndpointBatch` (default 20).
- `WebhookSender` reads the version from `BuildProperties` (`hookrelay/0.1.0`); the 2-arg constructor is kept for unit tests and uses `dev`.
- Added `spring.task.scheduling.shutdown.await-termination` so the scheduler drains on shutdown.
- The Apache HttpClient behind `TestRestTemplate` retries 429 responses, so the rate limit tests use the JDK `HttpClient`.

### Problems
- `./gradlew build` green (all E1-E7 tests). `@WebMvcTest` slices import `SliceSupportConfiguration` (limits beans, metrics, clock).

## E8

Branch: e8/app-skeleton

| Task | Status | Last commit | Next action |
|------|--------|-------------|-------------|
| Progress section | done | see git log | - |
| Build (Boot 4.2.0) | done | see git log | - |
| Jackson 3 + AMQP | done | see git log | - |
| Package moves, tests | done | see git log | - |
| Wire-format tests | done | see git log | - |

### Decisions
- Starters: webmvc, actuator, validation, data-jpa, flyway, security, opentelemetry, and `starter-rabbitmq` (Boot 4's `starter-amqp` is AMQP 1.0 only, no spring-rabbit). Test starters: webmvc-test, data-jpa-test, security-test, actuator-test, rabbitmq-test, restclient-test (for TestRestTemplate), plus `spring-boot-micrometer-tracing-test`.
- Jackson: `spring.jackson.use-jackson2-defaults: true` is set. Property order and null handling were already identical in the pinning tests; it is kept as the documented intent.
- AMQP: `JacksonJsonMessageConverter` (Jackson 3). Body, content type and `__TypeId__` header are pinned by `DeliveryMessageWireFormatTest`.
- Spring Framework 7 differences that changed the wire format and were fixed in code (no test expectation changed):
  - 413 reason phrase became "Content Too Large": `ProblemResponses` sets the title "Payload Too Large" again.
  - `ProblemDetail.type` is null by default, so `"type":"about:blank"` vanished: `ProblemDetailJsonConfig` registers a serializer that writes the Boot 3 shape (type, title, status, detail, instance, extras). Pinned in `EventWireFormatTest`.
- Tests: `@AutoConfigureTestRestTemplate` added to classes using `TestRestTemplate`; `@AutoConfigureObservability` replaced by `@AutoConfigureMetrics` + `@AutoConfigureTracing`; `findValuesAsText` -> `findValuesAsString`; Testcontainers 2 container classes (`org.testcontainers.postgresql.PostgreSQLContainer`, `org.testcontainers.rabbitmq.RabbitMQContainer`).
- No property renames were needed in `application.yml` (tests pass, tracing off by default test passes). `.trivyignore`, Docker and CI are other agents' files.
- No dependency overrides. Tomcat override removed. Gradle plugin `io.spring.dependency-management` stays 1.1.7.

### Verification
- `./gradlew build` green (spotless, 233 tests, bootJar 80.7 MB).
- Runtime: Spring Boot 4.2.0, Spring Framework 7.1.0, Jackson 3.1.8, springdoc 3.3.0.

### Problems
- None blocking. Docker daemon had to be started manually.

## E9

Branch: e9/app-skeleton

| Task | Status | Last commit | Next action |
|------|--------|-------------|-------------|
| Keyring, v2 format, config rules | done | see git log | - |
| SecretBackfill skips v2, startup key check | done | see git log | - |
| Admin status and reencrypt endpoints, audit, metrics | done | see git log | - |
| Gauge hookrelay.encryption.secrets | done | see git log | - |
| Tests (section 3.5) | done | see git log | - |

### Decisions
- The keyring is validated inside the `SecurityProperties` constructor (like `ApiKeys.parse`), so every rule fails at binding time and `SecurityPropertiesTest` needs no change (the "missing encryption key" test still fails at binding, now with the keyring message).
- `SecretCipher(String base64Key)` stays (legacy key only, id `v1`) so existing tests keep working.
- The startup key check (`EncryptionKeyCheck`) is invoked by `SecretBackfill.afterSingletonsInstantiated()` right after the backfill: this gives a deterministic order, which separate `SmartInitializingSingleton` beans do not.
- Re-encrypt uses keyset pagination on `id` (batches of 100, one transaction each) so rows that stay non-primary (skipped or failed) cannot cause an endless loop. Non-encrypted (plaintext) values are ignored by it (the backfill owns them).
- Audit entry: target type `encryption`, no target id (same as `dlq.purge`); details hold primary key id and counts. The admin counter is incremented by `AuditService` as for the other actions; `encryption.reencrypt` is pre-registered in `HookrelayMetrics`.
- `Endpoint` has no `@Version` column. A concurrent JPA update of the same row (e.g. endpoint update loaded before the re-encrypt) can write back the old ciphertext of `secret`; it is still decryptable (old key stays configured until retired) and a second re-encrypt fixes it. Re-encrypt does not touch `updated_at`.
- Tests: no existing test or expected value was changed. New: EncryptionKeyringTest, EncryptionKeyBindingTest, EncryptionAdminIntegrationTest, SecretBackfillV2Test, EncryptionStartupCheckTest (own containers, starts the app twice), V2SigningIntegrationTest. The v1 test vector was produced with the 0.2.0 algorithm.

### Verification
- `./gradlew build` green (spotless, all tests, bootJar).

### Problems
- A first full build failed in many Testcontainers tests while the Docker daemon was down; the re-run was green.

## E10

Branch: e10/app-skeleton

| Task | Status | Last commit | Next action |
|------|--------|-------------|-------------|
| Config rules, V6 migration, key material, repository, service, controller | done | see git log | - |
| Authentication (config first, DB with cache, last_used_at), startup check | done | see git log | - |
| Audit, gauge, metrics comment | done | see git log | - |
| Tests (section 3.8) | done | see git log | - |

### Decisions
- Plain JDBC (`ApiKeyRepository`) instead of JPA for `api_keys`: avoids Hibernate schema validation trouble with `CHAR(64)`; schema is exactly as in the contract.
- The "at least one configuration key" and negative-TTL rules are enforced in the `SecurityProperties` constructor (binding time); blank TTL binds to null and becomes 10s there. `@NotEmpty` removed from `apiKeys` (now `@DefaultValue` empty list).
- Startup check (`ApiKeyStartupCheck`) is called from `SecretBackfill` right after `EncryptionKeyCheck`, for the same timing.
- Hand-written cache (synchronized LinkedHashMap, 10,000 entries, FIFO eviction); TTL measured with the injected `Clock`. Revoked rows are cached as misses. Eviction on local revoke happens before and after commit.
- `last_used_at`: in-memory 60 s throttle per key plus the conditional UPDATE; runs in the filter, outside any transaction, errors swallowed.
- `SecurityConfig` takes `ObjectProvider<ApiKeyLookup>`, so `@WebMvcTest` slices without the bean keep working.
- JSON nulls are written (the global `use-jackson2-defaults` setting), like the other responses.
- Response `state` filter and `role` filter use enum request params; invalid values give 400.

- Tests: no existing test or expected value was changed (the new config rules live in a new `SecurityPropertiesApiKeysTest`; `SecurityPropertiesTest` is untouched). New: ApiKeyMaterialTest, ApiKeyApiIntegrationTest, ApiKeyCacheIntegrationTest (manual clock, TTL 3h), ApiKeyNoCacheIntegrationTest (TTL 0), ApiKeyRateLimitIntegrationTest, ApiKeyStartupCheckTest (own containers).

### Verification
- `./gradlew build` green (spotless, all tests, bootJar).

### Problems
- Apache HttpClient behind `TestRestTemplate` retries 429 using `Retry-After`; the rate limit test uses `java.net.http.HttpClient` instead.
