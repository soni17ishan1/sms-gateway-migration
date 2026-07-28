# SMS Gateway Migration Demo

A self-contained Java/Spring Boot demo of a production-style pattern for migrating an
SMS-sending service from Twilio to Infobip: a percentage-rollout feature flag decides which
provider handles a given request, a resilience4j circuit breaker protects against Infobip
outages by falling back to Twilio, and the whole flow is observable via structured logs and
Micrometer metrics. It runs end-to-end with **no real Twilio/Infobip credentials or SDKs** —
both providers are in-app stub HTTP servers (or WireMock, in the integration tests).

Full design spec: [`docs/superpowers/specs/2026-07-27-sms-gateway-migration-design.md`](docs/superpowers/specs/2026-07-27-sms-gateway-migration-design.md)
Full implementation plan: [`docs/superpowers/plans/2026-07-27-sms-gateway-migration-implementation.md`](docs/superpowers/plans/2026-07-27-sms-gateway-migration-implementation.md)

## Running it

```bash
mvn -q -DskipTests package
java -jar target/sms-gateway-migration-0.1.0.jar
# in another terminal, once /actuator/health returns {"status":"UP"}:
./scripts/demo.sh
```

`mvn test` runs the full suite (28 tests: unit, WebMvc slice, and two WireMock-backed
integration tests).

## The full flow

### Data flow diagram

GitHub, GitLab, and most modern editors (VS Code, JetBrains IDEs with the Mermaid plugin enabled)
render the Mermaid block below live. If your viewer doesn't render Mermaid, here's the same
diagram pre-rendered as an image:

![Data flow diagram](docs/images/data-flow-diagram.svg)

```mermaid
flowchart TD
    Client([Client]) -->|"POST /api/v1/messages<br/>{to, from, body}"| Controller[MessageController]
    Controller --> Service["MessageSendingService.send()"]
    Service --> Flag{"MigrationFlagService<br/>bucket = hash(to) % 100"}

    Flag -->|"bucket &gt;= rollout%<br/>(default 20%)<br/>PROVIDER = TWILIO"| Twilio["TwilioClient.send()<br/>(no circuit breaker)"]
    Flag -->|"bucket &lt; rollout%<br/>PROVIDER = INFOBIP"| CB{{"infobipCircuitBreaker<br/>CLOSED / OPEN / HALF_OPEN"}}

    CB -->|"call permitted"| Infobip["InfobipClient.send()"]
    CB -->|"OPEN: call rejected<br/>(CallNotPermittedException)"| Fallback["fallback: log +<br/>sms.fallback.count++"]
    Infobip -->|"ProviderException"| Fallback
    Infobip -->|success| Result([SendResult])
    Fallback --> Twilio
    Twilio --> Result

    Twilio -->|"HTTP POST form"| TwilioStub["TwilioStubController<br/>/dummy/twilio"]
    Infobip -->|"HTTP POST JSON"| InfobipStub["InfobipStubController<br/>/dummy/infobip"]
    Chaos(["POST /api/v1/admin/chaos/infobip<br/>?enabled=true"]) -.-> InfobipStub
    InfobipStub -->|"chaos ON &rarr; HTTP 500<br/>chaos OFF &rarr; 200 + messageId"| Infobip

    Result --> Metrics["MessagingMetrics<br/>(sms.send.*, sms.fallback.count)<br/>+ structured logs (MDC requestId, provider)"]

    subgraph asyncFlow["Async delivery callbacks"]
        TwilioCarrier(["Twilio webhook<br/>MessageSid, MessageStatus"]) -->|"POST /api/v1/webhooks/twilio"| Webhook[WebhookController]
        InfobipCarrier(["Infobip webhook<br/>results[].messageId/status"]) -->|"POST /api/v1/webhooks/infobip"| Webhook
        Webhook --> DeliveryMetric["sms.delivery.status<br/>+ structured log"]
    end
```

The circuit breaker only ever sits between `MessageSendingService` and `InfobipClient` — the
Twilio path (top branch) never touches it, per the design rationale in
["Why resilience4j?"](#why-resilience4j) below. The dotted line shows the chaos toggle acting on
the Infobip stub out-of-band from the request path, which is what lets `scripts/demo.sh` force a
simulated outage on demand.

### 1. A message comes in

`POST /api/v1/messages` (`MessageController`) accepts `{ "to", "from", "body" }` and hands it
straight to `MessageSendingService.send(...)` — the controller does no routing logic itself.

### 2. The flag decides the provider

`MigrationFlagService.resolveProvider(destinationNumber)` hashes the destination phone number
(`Math.floorMod(destinationNumber.hashCode(), 100)`) into a bucket in `[0, 100)` and compares it
to the configured `migration.infobip.rollout-percentage` (default `20`). The same phone number
always lands in the same bucket, so a given customer's traffic doesn't flip-flop between
providers between requests — this is what "sticky" means in an LaunchDarkly-style percentage
rollout, reproduced here by hand. Every evaluation logs one line:

```
flagKey=migration-to-infobip key=+15551234 bucket=42 rolloutPercentage=20 result=false reason=PERCENTAGE_ROLLOUT
```

### 3. The call is placed

- **Provider = Twilio:** `MessageSendingService` calls `TwilioClient` directly. No circuit
  breaker touches this path — Twilio is the trusted baseline being migrated *away from*, not the
  side of the system this demo is testing resilience against.
- **Provider = Infobip:** the call to `InfobipClient` is wrapped in a resilience4j
  `CircuitBreaker` named `infobipCircuitBreaker` (`MessageSendingService.sendViaInfobipWithFallback`).
  Any failure — a thrown exception from `InfobipClient`, or the breaker itself being open — is
  caught, logged (`event=fallback from=INFOBIP to=TWILIO reason=...`), counted
  (`sms.fallback.count`), and immediately retried against `TwilioClient` in the same request. The
  caller never sees the Infobip failure; they get a normal Twilio response.

Both `TwilioClient` and `InfobipClient` are just Spring `RestClient`s POSTing to a configurable
`base-url` — by default, `http://localhost:8080/dummy/twilio` and `.../dummy/infobip`, which are
in-app `@RestController`s (`TwilioStubController`, `InfobipStubController`) shaped like the real
providers' APIs (Twilio-style form POST + SID response, Infobip-style JSON + `messageId`
response). This gives a real HTTP hop end-to-end without ever touching a real provider.

### 4. Chaos, on demand

`InfobipStubController` holds an `AtomicBoolean`. `POST /api/v1/admin/chaos/infobip?enabled=true`
flips it, and every subsequent call to the Infobip stub returns HTTP 500 instead of succeeding —
simulating a live outage so you can watch the circuit breaker trip in real time (`scripts/demo.sh`
does exactly this).

### 5. Everything is logged and measured

Every provider call carries an MDC `requestId` (set once per HTTP request by `RequestIdFilter`)
and an MDC `provider` tag (set for the duration of each provider call), so every log line for a
single send — flag evaluation, attempt, result, fallback — can be grepped together. Micrometer
counters/timers (`sms.send.attempts`, `sms.send.success`, `sms.send.failure`,
`sms.send.duration`, `sms.fallback.count`, `sms.delivery.status`) plus resilience4j's own
`resilience4j.circuitbreaker.*` metrics are exposed at `/actuator/metrics` and
`/actuator/prometheus`; breaker state specifically at `/actuator/circuitbreakers`.

### 6. Delivery callbacks

Real Twilio/Infobip integrations get an asynchronous webhook once a message is actually
delivered (or fails) at the carrier level. `POST /api/v1/webhooks/twilio` (form-encoded
`MessageSid`/`MessageStatus`) and `POST /api/v1/webhooks/infobip` (JSON
`results[].messageId`/`status.groupName`) each normalize their provider-specific shape into one
internal `DeliveryStatusEvent`, log it, and increment `sms.delivery.status{provider,status}`. No
persistence — this demo only logs and counts, it doesn't store message history.

## Why resilience4j?

The spec called for "a resilience4j circuit breaker," but it's worth saying why that's the right
choice rather than just following instructions:

- **It's the standard for JVM microservices post-Hystrix.** Netflix Hystrix (the library most
  people still mentally reach for) went into maintenance mode in 2018. resilience4j is its
  spiritual successor: a lightweight, functional-style resilience toolkit (circuit breaker, rate
  limiter, retry, bulkhead, time limiter) with first-class Spring Boot 3 integration
  (`resilience4j-spring-boot3`).
- **It doesn't require a heavyweight runtime.** Unlike Hystrix's thread-pool isolation model,
  resilience4j's circuit breaker is just a state machine wrapping a function call — no extra
  thread pools, no separate dashboard service needed to see state (it's exposed straight through
  Spring Actuator).
- **Config-driven, not code-driven.** The breaker's tuning (thresholds, window size, wait
  duration) lives in `application.yml` under `resilience4j.circuitbreaker.instances.<name>`, so
  operators can retune it without a code change or redeploy of the decision logic itself.
- **Micrometer integration is native.** `resilience4j-micrometer` auto-registers breaker state,
  failure rate, and call counts as metrics with no extra plumbing — which is exactly what the
  spec's observability requirement needed.

The alternative considered and rejected was rolling a hand-written state machine (open/closed/
half-open) directly in `MessageSendingService`. That would have been more "self-contained" in the
sense of fewer dependencies, but it would have reimplemented — with more bugs, less test
coverage, and no community scrutiny — something resilience4j already does correctly, including
subtle correctness details this project's own test-writing surfaced (see "A real bug this
project hit," below).

## Configuration chosen, and why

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
| `sliding-window-type` | `COUNT_BASED` | Trips based on "last N calls," not "last N seconds." For a demo with bursty, on-demand traffic (via curl) rather than steady production QPS, a time-based window would either never accumulate enough samples or require a much longer demo run. Count-based gives a deterministic, fast-to-demonstrate trip. |
| `sliding-window-size` | `10` | Small enough to trip quickly once Infobip starts failing, large enough to not be dominated by a single blip. |
| `minimum-number-of-calls` | `5` | The breaker won't compute a failure rate — and therefore can't trip — until at least 5 calls have landed in the window, avoiding a false trip on the very first request after a restart. |
| `failure-rate-threshold` | `50%` | Majority-of-recent-calls-failing is a reasonable, easy-to-explain bar for "the provider is unhealthy" without being so strict (e.g. 90%) that it tolerates a mostly-broken provider, or so loose (e.g. 10%) that normal transient blips trip it. |
| `wait-duration-in-open-state` | `10s` | Long enough to be clearly observable in a live demo (you can watch it stay OPEN, then recover), short enough that the demo script doesn't take minutes. A real production value would likely be longer (30s-2min) to avoid hammering a still-recovering dependency. |
| `permitted-number-of-calls-in-half-open-state` | `3` | A small probe batch — enough to get a statistically meaningful signal ("is Infobip actually healthy again?") before fully reopening the gate, without sending a full flood of real traffic at a provider that might still be recovering. |
| `automatic-transition-from-open-to-half-open-enabled` | `true` | Without this, the breaker only re-evaluates on the *next incoming call* after the wait duration — which is fine for constant traffic, but in a low-traffic demo (or a real low-volume integration) could leave the breaker OPEN indefinitely if no request happens to arrive right after the wait elapses. Automatic transition means recovery doesn't depend on request timing. |

**Circuit-breaker wiring is programmatic, not `@CircuitBreaker`-annotated.** `MessageSendingService.send()`
calls a sibling method (`sendViaInfobipWithFallback`) on `this` to conditionally apply the
breaker only on the Infobip path. Spring's `@CircuitBreaker` annotation works via an AOP proxy;
a self-invocation like that bypasses the proxy entirely and would silently skip the breaker with
no error — a classic, easy-to-miss Spring AOP pitfall. Using
`CircuitBreaker.decorateSupplier(...)` directly (`MessageSendingService.java:51`) sidesteps the
proxy issue completely and is also far easier to unit test (a real `CircuitBreakerRegistry` built
in-test needs no Spring context at all).

**A real bug this project hit, worth calling out:** an early version of the circuit-breaker
integration test reset the breaker between test methods with `CircuitBreaker.reset()`. Tracing
resilience4j's actual source showed `reset()` swaps in a fresh closed state *without* cancelling
a previously-scheduled auto-transition-to-half-open task — so a timer left over from one test
could silently fire mid-way through the next one. The fix was `transitionToClosedState()`
instead, which correctly cancels any pending scheduled transition. This is exactly the kind of
subtlety that justifies leaning on a well-exercised library instead of hand-rolling the state
machine.

### Count-based failure tracking vs. time-based recovery — two different clocks, on purpose

`sliding-window-type: COUNT_BASED` means the breaker's failure rate is computed over the *last N
calls*, not the *last N seconds*. There is no time decay on that count — a failure from an hour
ago counts exactly as much as a failure from one second ago, as long as it's still within the
last `sliding-window-size` calls. That surprises people the first time they hit it, so it's worth
being explicit: **this project deliberately uses two separate "clocks," not one**, and conflating
them is the most common way to misread circuit-breaker behavior:

1. **"Is the provider healthy?"** — answered by call *outcomes*, tracked by count
   (`sliding-window-size`, `minimum-number-of-calls`, `failure-rate-threshold`). This clock only
   moves when a real call happens.
2. **"How long do we back off before checking again?"** — answered by wall-clock time
   (`wait-duration-in-open-state`), running on its own scheduled timer once the breaker opens,
   completely independent of whether any calls arrive.

**Why not just one clock?** Two designs that collapse this into a single mechanism both have real
problems:

- **Pure time-based window** (bucket failures into "last N seconds" instead of "last N calls").
  For steady, high-QPS production traffic this works well — but for anything bursty or low-volume
  (a curl-driven demo, or a real integration that only sends a handful of messages a minute), the
  window can go long stretches without enough samples to ever compute a meaningful rate. The
  breaker effectively stops functioning during quiet periods, and a real outage that happens to
  fall in a quiet period could go undetected far longer than `wait-duration-in-open-state` would
  ever leave a healthy provider blocked.
- **Count-based window with *no* independent recovery timer** (i.e.
  `automatic-transition-from-open-to-half-open-enabled: false`). The breaker still un-blocks
  correctly eventually, but only gets re-evaluated *when the next call happens to arrive* — so on
  a quiet integration, the breaker's reported state can sit at `OPEN` well past
  `wait-duration-in-open-state`, understating recovery to anyone watching
  `/actuator/circuitbreakers`, and the very first customer to send a message after a long gap eats
  the one call that finally triggers re-evaluation.

Combining count-based failure evidence with a wall-clock recovery timer avoids both problems:
failure detection isn't diluted by picking an arbitrary calendar window, and recovery isn't
gated on traffic happening to arrive at the right moment. This is also simpler to reason about
than a hand-rolled alternative like "reset the failure counter every wall-clock hour" — that
approach (close to what a first intuition reaches for) ties health *evidence* to an arbitrary
clock boundary: a burst of failures split across two reset-hour windows could dodge a threshold
that a true last-N-calls view would have caught, and a genuinely recovered provider still has to
wait for the top of the hour rather than being probed as soon as the wait duration elapses.

### `CLOSED` → `OPEN` → `HALF_OPEN`, worked example

This is the exact sequence `./scripts/demo.sh` produces — run it yourself to watch it live, or
follow the real captured output below (`sliding-window-size: 10`, `minimum-number-of-calls: 5`,
`failure-rate-threshold: 50%`, `wait-duration-in-open-state: 10s`,
`permitted-number-of-calls-in-half-open-state: 3`):

| Step | What happens | Buffered calls | Failed | Failure rate | State after |
|---|---|---|---|---|---|
| Baseline traffic (chaos off) | 2 messages bucketed to Infobip, both succeed | 2 | 0 | n/a (below `minimum-number-of-calls`) | `CLOSED` |
| Chaos enabled, then 3 more Infobip-bucketed sends | All 3 fail (stub returns 500); window now has 5 buffered calls (2 old successes + 3 new failures) — `minimum-number-of-calls` reached, 3/5 = 60% ≥ 50% threshold | 5 | 3 | **60%** | trips to **`OPEN`** |
| A 4th forced-Infobip send, same burst | Breaker is already `OPEN` — the call is rejected immediately (`CallNotPermittedException`) *without ever calling Infobip*, and falls back to Twilio like every other rejected/failed call | 5 (unchanged — rejected calls don't enter the window) | 3 | 60% | `OPEN` |
| Chaos disabled | No effect by itself — the breaker doesn't know Infobip recovered until it actually probes it | 5 | 3 | 60% | still `OPEN` |
| Wait 11s (`wait-duration-in-open-state` is 10s) | Nothing sent — the scheduled timer fires on its own | 5 | 3 | 60% | auto-transitions to **`HALF_OPEN`** |
| 3 recovery sends to Infobip | Exactly `permitted-number-of-calls-in-half-open-state` (3) probe calls let through; Infobip is healthy again (chaos off) so all 3 succeed → 0% failure rate for the probe batch | 0 (ring buffer reset on close) | 0 | `-1.0%` (resilience4j's "no data" sentinel) | closes to **`CLOSED`** |

Two things worth noticing in that table: rejected calls (the 4th forced send) never touch the
failure-rate calculation at all — only calls that actually reached Infobip count as evidence, one
way or the other — and the transition out of `OPEN` never waited on a request; it happened on the
breaker's own schedule the moment 10 seconds had passed, exactly as
"[Count-based failure tracking vs. time-based recovery](#count-based-failure-tracking-vs-time-based-recovery--two-different-clocks-on-purpose)"
above describes.

If the 3 probe calls in `HALF_OPEN` had instead failed (e.g., chaos was still on, or Infobip was
still genuinely unhealthy), the breaker would have gone straight back to `OPEN` and started
another 10-second wait — it doesn't require a fixed number of failed recovery attempts before
giving up; it just keeps retrying on that same wait-duration cadence until a probe batch
actually succeeds.

## Trade-offs

- **Hand-rolled flag vs. a real flag SDK (LaunchDarkly, etc.).** The spec explicitly asked for
  this ("simple log is fine") to keep the demo dependency-free and runnable offline. The
  trade-off: no remote kill-switch, no per-user targeting rules beyond the phone-number hash, no
  audit trail of who changed the rollout percentage and when — all things a real flag service
  gives you. In production, this hand-rolled version would be the first thing replaced.
- **In-app stub servers vs. WireMock everywhere.** Stubs are what the demo actually runs against
  live (so `scripts/demo.sh` needs no extra process); WireMock is used only in the automated
  integration tests, because it lets each test independently script very specific
  success/failure/latency scenarios (e.g., "500 exactly 4 times") that a shared, hand-written
  stub controller would be more awkward to parameterize per-test. The trade-off is two slightly
  different fake-Infobip implementations to keep mentally in sync — acceptable here because both
  are thin and both are pinned to the same DTOs.
- **Circuit breaker only on Infobip, never on Twilio.** This mirrors the real migration scenario
  (Twilio is the known-good system being migrated away from) but means a genuine Twilio outage
  during the transition has no automated fallback in this demo — a real rollout would likely want
  some protection on both legs, or at minimum an alert, once traffic share on the new provider
  grows.
- **No retry policy, only fallback.** A failed Infobip call falls back to Twilio immediately
  rather than retrying Infobip first. This trades a slightly higher fallback rate on transient
  blips for lower latency and much simpler test/demo behavior (a retry-then-fallback design has
  more timing permutations to reason about and demonstrate).

## Pros

- **Provably correct, not just plausible.** Both the happy path and the failure/recovery path are
  exercised by integration tests hitting real HTTP endpoints (via WireMock), not just unit tests
  with mocked collaborators — so "the circuit breaker actually opens and skips Infobip" is a
  passing assertion, not an assumption.
- **Fully offline and credential-free.** Anyone can clone this and run the whole flow — including
  simulated provider outages — without a Twilio or Infobip account, API key, or network access to
  either provider.
- **Config over code for the resilience policy.** Retuning breaker sensitivity is an
  `application.yml` change, not a redeploy of `MessageSendingService`.
- **Observability was designed in from the start**, not bolted on: structured log lines,
  MDC correlation, and Micrometer metrics all exist because the spec required them for exactly
  this kind of "watch the migration happen" use case, and the demo script exercises all of it.

## Cons

- **This is explicitly a demo, not a production service.** No authentication on any endpoint
  (including the chaos toggle — you would never ship that switch to production without locking
  it down hard), no message persistence/history, no real provider SDKs or retries with backoff.
- **The hash-based rollout bucket is a per-process, not cross-instance, guarantee.** It's
  deterministic within any single JVM process (Java's `String.hashCode()` algorithm is specified
  and stable across JVM versions/restarts), but there's no shared state or dashboard — you can't
  see "what % is actually flowing to Infobip right now" without querying the metrics endpoint
  yourself.
- **Twilio has no circuit breaker at all**, as noted above — an intentional scope choice, but a
  real gap if Twilio itself degrades mid-migration.
- **`docs/superpowers/plans/` and this README describe a project sized for demonstrating the
  pattern, not the amount of hardening (input validation, malformed-webhook handling, retry
  budgets, structured error responses) a shippable integration would need.**
