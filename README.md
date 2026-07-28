# SMS Gateway Migration Demo

A demo of migrating an SMS service from Twilio to Infobip: a percentage-rollout flag picks the
provider, a resilience4j circuit breaker falls back to Twilio on Infobip failure, and everything
is observable via logs and metrics. **No real Twilio/Infobip credentials or SDKs** — both
providers are in-app stubs (or WireMock, in tests).

Design spec: [`docs/superpowers/specs/`](docs/superpowers/specs/2026-07-27-sms-gateway-migration-design.md) · Implementation plan: [`docs/superpowers/plans/`](docs/superpowers/plans/2026-07-27-sms-gateway-migration-implementation.md)

## Running it

```bash
mvn -q -DskipTests package
java -jar target/sms-gateway-migration-0.1.0.jar
# once /actuator/health returns {"status":"UP"}, in another terminal:
./scripts/demo.sh
```

`mvn test` runs the full suite (28 tests).

## How a message flows

![Data flow diagram](docs/images/data-flow-diagram.svg)

1. `POST /api/v1/messages` → `MessageController` → `MessageSendingService`.
2. **Flag decision:** `MigrationFlagService` hashes the destination number into a bucket
   `[0, 100)` and compares it to `migration.infobip.rollout-percentage` (default `20`). Same
   number → same bucket, every time (sticky, like a real percentage rollout flag).
3. **Twilio bucket:** call `TwilioClient` directly, no circuit breaker.
   **Infobip bucket:** call `InfobipClient` through `infobipCircuitBreaker`. Any failure —
   thrown exception or an open breaker — falls back to `TwilioClient` in the same request.
4. Both clients POST to a configurable `base-url`, defaulting to in-app stub controllers shaped
   like the real provider APIs — a real HTTP hop, no real provider involved.
5. `POST /api/v1/admin/chaos/infobip?enabled=true` flips the Infobip stub to return 500s, so you
   can watch the breaker trip live.
6. Every request carries an MDC `requestId`; every provider call carries MDC `provider`.
   Counters/timers (`sms.send.*`, `sms.fallback.count`, `sms.delivery.status`) plus resilience4j's
   own metrics are on `/actuator/metrics` and `/actuator/prometheus`; breaker state on
   `/actuator/circuitbreakers`.
7. `POST /api/v1/webhooks/{twilio,infobip}` normalize each provider's delivery-callback shape into
   one internal event — logged and counted, not persisted.

## Why resilience4j?

- The standard post-Hystrix resilience library for the JVM — lightweight, no thread-pool
  isolation overhead, native Spring Boot 3 + Micrometer integration.
- Config-driven: tuning lives in `application.yml`, not code.
- Rolling a hand-written open/closed/half-open state machine would just reimplement this, with
  more bugs and no community scrutiny — see the real bug this project hit, below.

**Wiring is programmatic** (`CircuitBreaker.decorateSupplier(...)`), not `@CircuitBreaker`. The
orchestrator calls a sibling method on `this`; that self-invocation would silently bypass
Spring's AOP proxy if this were annotation-based, skipping the breaker with no error.

## Circuit breaker states

```mermaid
stateDiagram-v2
    [*] --> CLOSED
    CLOSED --> OPEN: failure rate >= 50%<br/>(after 5+ calls)
    OPEN --> HALF_OPEN: wait 10s elapses<br/>(automatic, no call needed)
    HALF_OPEN --> CLOSED: probe batch (3 calls)<br/>all succeed
    HALF_OPEN --> OPEN: any probe fails
```

| State | Enters when | While in this state | Exits when |
|---|---|---|---|
| `CLOSED` | Default at startup, or a probe batch in `HALF_OPEN` all succeeds | Every call goes to Infobip normally; each outcome (success/failure) is recorded into the last-10-calls window | Failure rate ≥ 50% once at least 5 calls are recorded → `OPEN` |
| `OPEN` | `CLOSED` trips, or a `HALF_OPEN` probe fails | Every call is rejected instantly (`CallNotPermittedException`) — Infobip is never actually contacted — and falls back to Twilio | `wait-duration-in-open-state` (10s) elapses — on its own scheduled timer, no call required → `HALF_OPEN` |
| `HALF_OPEN` | `OPEN`'s wait duration elapses | Exactly `permitted-number-of-calls-in-half-open-state` (3) calls are let through as real probes against Infobip; anything beyond that count is still rejected until the probe batch resolves | All 3 probes succeed → `CLOSED` (window resets). Any probe fails → back to `OPEN`, new 10s wait starts |

The two things people most often get wrong: **rejected calls in `OPEN` never touch Infobip at
all** (the breaker short-circuits before any HTTP call is attempted), and **the `OPEN → HALF_OPEN`
transition doesn't wait for traffic** — it's a real timer, so the breaker can recover while
nobody's sending anything.

## Configuration

```yaml
resilience4j:
  circuitbreaker:
    instances:
      infobipCircuitBreaker:
        failure-rate-threshold: 50
        wait-duration-in-open-state: 10s
        sliding-window-type: COUNT_BASED
        sliding-window-size: 10
        minimum-number-of-calls: 5
        permitted-number-of-calls-in-half-open-state: 3
        automatic-transition-from-open-to-half-open-enabled: true
```

| Setting | Value | Why |
|---|---|---|
| `sliding-window-type` | `COUNT_BASED` | Trips on the last N *calls*, not last N seconds — works for bursty/low-volume traffic where a time window may never fill up. |
| `sliding-window-size` | `10` | Trips fast, not dominated by one blip. |
| `minimum-number-of-calls` | `5` | No rate computed (so no trip) until 5 calls have happened. |
| `failure-rate-threshold` | `50%` | Majority-failing = unhealthy. |
| `wait-duration-in-open-state` | `10s` | Short enough to demo quickly; production would likely use 30s–2min. |
| `permitted-number-of-calls-in-half-open-state` | `3` | Small probe batch before fully reopening the gate. |
| `automatic-transition-from-open-to-half-open-enabled` | `true` | Recovery check runs on a timer, not on the next lucky request — matters on low-traffic integrations. |

### Count-based ≠ time-based — two different clocks

`COUNT_BASED` means no time decay: a failure from an hour ago counts the same as one from a
second ago, as long as it's still within the last 10 calls. That's *intentional* — this breaker
runs two independent clocks:

1. **Is the provider healthy?** → answered by call outcomes (count-based).
2. **How long do we back off?** → answered by wall-clock time (`wait-duration-in-open-state`),
   on its own timer, independent of whether any calls arrive.

A pure time-based window would go quiet (and stop detecting failures) on bursty/low-volume
traffic. A count-based window with no timer would leave the breaker stuck `OPEN` until the next
call happens to arrive, however long that takes. Splitting the two avoids both.

### Worked example (this is what `scripts/demo.sh` produces)

| Step | Buffered | Failed | Rate | State after |
|---|---|---|---|---|
| 2 baseline Infobip sends succeed | 2 | 0 | n/a (< min calls) | `CLOSED` |
| Chaos on, 3 more Infobip sends fail | 5 | 3 | 60% | **`OPEN`** |
| 4th send while still `OPEN` | 5 (rejected calls don't count) | 3 | 60% | `OPEN` |
| Chaos off (breaker doesn't know yet) | 5 | 3 | 60% | `OPEN` |
| Wait 11s — timer fires on its own, no call needed | 5 | 3 | 60% | **`HALF_OPEN`** |
| 3 probe calls succeed (Infobip healthy again) | 0 (reset) | 0 | −1% (no data) | **`CLOSED`** |

If the 3 probes had failed instead, it goes straight back to `OPEN` and waits another 10s —
no limit on retries, it just keeps trying until a probe batch succeeds.

## Trade-offs

- **Hand-rolled flag, not a real flag SDK** — dependency-free and offline-runnable, at the cost
  of no remote kill-switch or audit trail.
- **In-app stubs for the live demo, WireMock for tests** — two fakes to keep in sync, but each
  fits its job better.
- **No breaker on Twilio** — mirrors the real migration (Twilio is the trusted baseline), but a
  genuine Twilio outage has no fallback here.
- **Fallback, not retry-then-fallback** — lower latency and simpler behavior, at the cost of
  falling back a bit more eagerly on transient blips.

## Pros of this migration strategy

- **Blast-radius control** — a bad Infobip integration only affects the rollout percentage's
  slice of traffic; dial it back to 0% instantly, no deploy needed.
- **Real-traffic validation before full cutover** — the new provider gets exercised under actual
  production load and number patterns, not just synthetic pre-launch tests.
- **Self-healing during the transition** — the circuit breaker turns a flaky Infobip into "still
  on Twilio," not a customer-facing outage.
- **No mid-investigation flip-flopping** — sticky bucketing keeps a given number on one provider,
  so support/debugging isn't chasing a number that silently switched providers.
- **Decoupled from release cycles** — the rollout percentage is an operational dial, reactable in
  minutes, not tied to a code deploy.

## Cons of this migration strategy

- **Dual-vendor overhead for the whole window** — cost, support, monitoring, and on-call
  familiarity are needed for both providers simultaneously until the migration finishes.
- **The breaker only catches hard failures** — a provider that's "up" but degraded (slower
  delivery, worse deliverability, different carrier coverage) won't trip it, so quality
  regressions can go unnoticed while the breaker stays `CLOSED`.
- **Fallback can mask the real signal** — every Infobip failure is silently absorbed by Twilio; if
  nobody's watching `sms.fallback.count`, the migration can quietly regress to ~100% Twilio in
  practice without anyone noticing.
- **Coarse targeting** — hash bucketing shifts a random percentage of numbers, not a specific
  segment (one region, one customer tier) without extra logic.
- **No auto-promotion** — nothing raises the percentage automatically as Infobip proves itself; a
  human has to keep watching and turning the dial.
- **The safety net has no safety net** — Twilio (the fallback target) has no circuit breaker of
  its own, so a Twilio outage during the migration is a single point of failure.
- **No replay/backfill** — rolling back to 0% doesn't retroactively fix or resend messages that
  already went out through a misbehaving Infobip during a bad window.

## Future enhancement: async retry via SQS + Lambda

![Future async retry via SQS and Lambda](docs/images/future-async-retry.svg)

The queues are named for the provider that will *send*, not the one that failed — each queue is
the other provider's async fallback:

- **Twilio send fails** (the primary path today has no breaker or fallback at all) → message goes
  to `infobip-fallback-queue` → a Lambda consumes it and sends via Infobip.
- **Infobip fails, and the existing synchronous circuit-breaker fallback to Twilio also fails in
  the same request** → message goes to `twilio-fallback-queue` → a Lambda consumes it and sends
  via Twilio, on its own schedule (SQS visibility timeout as backoff, a DLQ + alert after N
  attempts).

This is a durable, cross-provider version of the same fallback idea already used synchronously —
just extended to cover the case both providers fail at once, and to finally give the Twilio-primary
path (currently a documented Con: no breaker, no fallback) a safety net too.

It would also add real complexity worth weighing before building it:

- **Ordering isn't guaranteed** on a standard SQS queue — a FIFO queue would be needed if message
  order ever matters (e.g. multi-part messages), at a throughput/cost cost.
- **At-least-once delivery** means a Lambda retry could double-send unless sends are made
  idempotent (e.g. a dedup key on the original request).
- **The API contract changes** — "accepted" and "actually sent" are no longer the same moment, so
  callers who need delivery confirmation would need a status-lookup or webhook, not just the
  current synchronous response.
- **Two more queues and two more Lambdas to operate** — depth, age, and DLQ alerting for each,
  on top of the circuit breaker's own metrics.
