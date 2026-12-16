# 0009. Spring Boot 4 migration

## Status

Accepted

## Date

2026-12-15

## Context

hookrelay ran on Spring Boot 3.5.16. Two problems pushed us to move:

- Two `spring-webmvc` CVEs (CVE-2026-47884, CVE-2026-47890) are fixed only in
  Spring Framework 7. We accepted them temporarily in `.trivyignore` (ADR-008) with an
  expiry of 2027-03-31.
- A `tomcat.version` override in `build.gradle.kts` existed only because Boot 3.5.16
  manages a vulnerable Tomcat 10.1.
- Spring Boot 3.5 is the last 3.x line, so new fixes land on 4.x first. Check the
  Spring Boot support policy for current dates.

## Decision

We move to Spring Boot 4.2.0 and its library generation: Spring Framework 7,
Spring Security 7, Hibernate 7, Jackson 3, Tomcat 11, Testcontainers 2 and JUnit 6,
with springdoc-openapi 3.3.0. Java 21 and Gradle 8.14 stay.

The migration is behaviour-neutral. REST API, webhook bytes and headers, database
migrations, RabbitMQ message JSON, environment variables, metrics, logs and Actuator
paths do not change. Jackson 3 changed some defaults, so the JSON wire format is
frozen: the mapper is configured to produce the same output as on Boot 3, and tests
pin an API response and an AMQP message. Old and new instances can share a broker
during a rolling upgrade.

## Alternatives

- **Stay on 3.5 and keep the ignores.** No migration work, but the CVEs stay open
  and the risk acceptance expires on 2027-03-31.
- **Commercial support for 3.5.** May provide fixes for the 3.x line, but adds cost
  and a vendor dependency for a project that can simply upgrade.
- **Spring Boot 4.1.x.** A smaller step, but it is not the newest line and would
  need another move soon.

## Consequences

- The CVEs are closed, the Tomcat override is gone and `.trivyignore` is empty.
- Our code uses Jackson 3 (`tools.jackson.*`); Jackson 2 is gone from our code, though
  some transitive libraries may still bring it.
- Tests use Testcontainers 2 with renamed artifacts.
- Dependabot keeps Boot 4.x minors automatic and still holds back major versions.
- Boot 5 and Java 25 are future work and need their own decision.
