# SMS Gateway Migration Demo — Design

**Date**: 2026-07-27
**Status**: Approved for implementation planning

## Purpose

A self-contained Java/Spring Boot demo showing a production-style pattern for migrating
an SMS-sending service from Twilio to Infobip: a percentage-rollout feature flag decides
which provider handles a given request, a resilience4j circuit breaker protects against
Infobip outages by falling back to Twilio, and the whole flow is observable via
structured logs and Micrometer metrics. The demo must be runnable end-to-end with no
real Twilio/Infobip credentials.

## Stack

- Java 21 (LTS), Maven, Spring Boot 3.3.x
- resilience4j-spring-boot3 (circuit breaker)
- Micrometer + Spring Boot Actuator (metrics)
- SLF4J/Logback (structured key=value log lines)
- JUnit 5, Mockito, WireMock (tests)

## Project layout

```
sms-gateway-migration/
  pom.xml
  src/main/java/com/example/smsgateway/
    SmsGatewayApplication.java
    api/            MessageController, ChaosController, dto/
    provider/       SmsProviderClient (interface), TwilioClient, InfobipClient, dto/
    flag/           MigrationFlagService
    service/        MessageSendingService
    webhook/        WebhookController, dto/
    stub/           TwilioStubController, InfobipStubController
    metrics/        MessagingMetrics
  src/main/resources/application.yml
  src/test/java/... (unit tests mirroring main packages)
  src/test/java/.../integration/ (WireMock-based tests)
  scripts/demo.sh
```

Package: `com.example.smsgateway`.

## Components

### `SmsProviderClient` (interface)

```java
SendResult send(SendSmsRequest request); // throws ProviderException
```

Both `TwilioClient` and `InfobipClient` implement this. Each builds a request payload
shaped like the real provider's API:

- **Twilio-shaped**: form-post-style `To`/`From`/`Body`, response includes a Twilio-style
  message SID and status (`queued`).
- **Infobip-shaped**: JSON `messages[].destinations`/`text`, response includes an
  Infobip-style `messageId` and status group.

Each client POSTs via Spring's `RestClient` to a configurable `base-url`
(`twilio.base-url` / `infobip.base-url`), defaulting to the in-app stub controllers
(`http://localhost:${server.port}/dummy/twilio`, `.../dummy/infobip`). This gives a real
HTTP hop even though both "providers" are fakes.

### `stub` package — embedded fake provider servers

`TwilioStubController` and `InfobipStubController` expose endpoints shaped like the real
provider APIs and return canned success responses. `InfobipStubController` also holds an
`AtomicBoolean chaosEnabled` — when true, it returns HTTP 500 for every request instead of
succeeding, simulating a provider outage.

### `MigrationFlagService`

Reads `migration.infobip.rollout-percentage` (0-100) from config. For each request, hashes
the destination phone number to a stable bucket in [0, 100) and compares it to the
configured percentage — the same phone number always buckets the same way (sticky, like a
real LaunchDarkly percentage rollout). Logs one line per evaluation:

```
flagKey=migration-to-infobip key=+15551234 bucket=42 rolloutPercentage=20 result=false reason=PERCENTAGE_ROLLOUT
```

### `MessageSendingService` (orchestrator)

1. Ask `MigrationFlagService` for the primary provider for this request's destination number.
2. If primary = **Infobip**: call `InfobipClient.send(...)` wrapped in a resilience4j
   `CircuitBreaker` named `infobipCircuitBreaker`. Any exception (HTTP error status mapped
   to an exception, timeout, connection failure) counts as a circuit-breaker failure. When
   the call fails or the circuit is open, recover by calling `TwilioClient.send(...)`
   instead, log the fallback with a reason, and increment a fallback metric.
3. If primary = **Twilio**: call `TwilioClient.send(...)` directly — no circuit breaker,
   since Twilio is the trusted baseline being migrated away from, not the failure-prone
   side of this demo.

### Chaos toggle (demo control)

`POST /api/v1/admin/chaos/infobip?enabled=true|false` flips
`InfobipStubController`'s `AtomicBoolean`, so the operator can watch the circuit breaker
trip and traffic fail over to Twilio live, via curl and log output, without waiting for a
real outage.

### Webhooks

`POST /api/v1/webhooks/twilio` and `POST /api/v1/webhooks/infobip` accept each provider's
real delivery-status callback shape, normalize into a common `DeliveryStatusEvent`
(messageId, status, provider, timestamp), log it, and increment
`sms.delivery.status{provider,status}`. No persistence — logging only.

## Metrics (Micrometer, via Actuator `/actuator/prometheus`, `/actuator/metrics`)

- `sms.send.attempts{provider}` — counter
- `sms.send.success{provider}` — counter
- `sms.send.failure{provider}` — counter
- `sms.send.duration{provider}` — timer
- `sms.fallback.count{from,to}` — counter, incremented on every Infobip→Twilio fallback
- `sms.delivery.status{provider,status}` — counter
- resilience4j's own `resilience4j.circuitbreaker.*` metrics, auto-registered via
  `resilience4j-micrometer` (state, buffered calls, failure rate)

## Logging

One structured key=value log line per key event: flag evaluation, provider call attempt,
provider call result, circuit breaker state transition, fallback triggered. Each request
carries an MDC `requestId` and `provider` field so lines for a single send can be
correlated and grepped.

## Configuration (`application.yml`)

- `migration.infobip.rollout-percentage` (default e.g. `20`)
- `twilio.base-url`, `infobip.base-url` (default to in-app stub endpoints)
- resilience4j `infobipCircuitBreaker` config: failure-rate-threshold, wait-duration-in-open-state,
  sliding-window-size, permitted-calls-in-half-open-state
- Actuator: expose `health`, `metrics`, `prometheus`, `circuitbreakers` endpoints

## Testing

### Unit tests

- `MigrationFlagServiceTest` — bucketing distribution across many phone numbers roughly
  matches configured percentage; same number always buckets the same way.
- `MessageSendingServiceTest` — Mockito mocks of both clients; verifies fallback logic,
  metric increments, and that the Twilio-primary path never touches the circuit breaker.

### Integration tests

`@SpringBootTest` with WireMock standing in for both providers' HTTP endpoints
(overriding `twilio.base-url` / `infobip.base-url` test properties), proving over real
HTTP that:

- The happy path hits whichever provider the flag selects.
- Infobip returning 500/timeout repeatedly trips the circuit breaker, and subsequent
  sends go straight to Twilio without calling Infobip while the breaker is open.
- Both webhook shapes normalize correctly.

### `scripts/demo.sh`

A curl walkthrough: send a few messages, flip the chaos toggle on, send more (observe
fallback), inspect `/actuator/metrics` and circuit breaker state, flip chaos off, confirm
recovery (half-open → closed).

## Out of scope

- Real Twilio/Infobip credentials or SDKs — everything is a dummy/stub.
- Message persistence or a database.
- A real feature-flag SDK (LaunchDarkly) — the flag logic is hand-rolled with equivalent
  logging semantics, per explicit request ("simple log is fine").
- Authentication/authorization on the API.
