# SMS Gateway Migration Demo — Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Build a self-contained Java/Spring Boot demo of a Twilio→Infobip SMS migration pattern: a sticky percentage-rollout flag picks the provider, a resilience4j circuit breaker falls back Infobip→Twilio on failure, and everything is observable via structured logs and Micrometer metrics — runnable end-to-end with zero real Twilio/Infobip credentials or SDKs.

**Architecture:** `MessageController` accepts a send request and delegates to `MessageSendingService`, which asks `MigrationFlagService` for the destination's bucketed provider, then calls `TwilioClient`/`InfobipClient` (both implementing `SmsProviderClient`, both POSTing via Spring `RestClient` to configurable base URLs). Infobip calls are wrapped in a named resilience4j `CircuitBreaker`; any failure (including an open breaker) triggers a fallback to Twilio. In-app `stub` controllers stand in for the real provider HTTP APIs (and are what the demo talks to by default); a chaos toggle flips the Infobip stub to return 500s on demand. Webhook endpoints normalize each provider's delivery-callback shape into one internal event and log/count it.

**Tech Stack:** Java 21, Maven, Spring Boot 3.3.13, resilience4j-spring-boot3 2.4.0 + resilience4j-micrometer 2.4.0, Micrometer + micrometer-registry-prometheus + Spring Boot Actuator, SLF4J/Logback, JUnit 5 + Mockito + AssertJ (via spring-boot-starter-test), WireMock (org.wiremock:wiremock-standalone 3.13.2, test scope).

## Global Constraints

- Java 21 (LTS), Maven, Spring Boot 3.3.x — pin to exact patch **3.3.13**.
- resilience4j-spring-boot3 for the circuit breaker — pin to **2.4.0** (resilience4j-micrometer must match the same version).
- Micrometer + Spring Boot Actuator for metrics; expose only `health`, `metrics`, `prometheus`, `circuitbreakers` on `management.endpoints.web.exposure.include`.
- SLF4J/Logback structured key=value log lines for every key event (flag evaluation, provider call attempt, provider call result, circuit breaker fallback). Every request carries an MDC `requestId`; provider-call log lines also carry MDC `provider`.
- Tests: JUnit 5, Mockito, AssertJ, WireMock only — no Testcontainers, no real network calls.
- Package root: `com.example.smsgateway`.
- **No real Twilio/Infobip credentials or SDKs anywhere** — every provider interaction is a dummy/stub, whether hit directly (unit tests, in-app stub controllers) or via WireMock (integration tests). Do not add a Twilio/Infobip SDK dependency.
- No message persistence or database of any kind.
- No real feature-flag SDK (e.g. LaunchDarkly) — the rollout flag is hand-rolled with log-line semantics equivalent to a real flag evaluation.
- No authentication/authorization on any API endpoint.

---

## File Structure

```
sms-gateway-migration/
  pom.xml
  scripts/demo.sh
  src/main/resources/application.yml
  src/main/java/com/example/smsgateway/
    SmsGatewayApplication.java
    flag/MigrationFlagService.java
    provider/SmsProviderClient.java
    provider/ProviderException.java
    provider/TwilioClient.java
    provider/InfobipClient.java
    provider/dto/SendSmsRequest.java
    provider/dto/SendResult.java
    provider/dto/TwilioSendResponse.java
    provider/dto/InfobipDestination.java
    provider/dto/InfobipMessage.java
    provider/dto/InfobipSendRequest.java
    provider/dto/InfobipStatus.java
    provider/dto/InfobipMessageResult.java
    provider/dto/InfobipSendResponse.java
    stub/TwilioStubController.java
    stub/InfobipStubController.java
    metrics/MessagingMetrics.java
    service/MessageSendingService.java
    api/RequestIdFilter.java
    api/MessageController.java
    api/ChaosController.java
    api/dto/SendMessageRequest.java
    api/dto/SendMessageResponse.java
    webhook/WebhookController.java
    webhook/dto/DeliveryStatusEvent.java
    webhook/dto/InfobipWebhookRequest.java
    webhook/dto/InfobipWebhookResult.java
    webhook/dto/InfobipWebhookStatus.java
  src/test/java/com/example/smsgateway/
    SmsGatewayApplicationTests.java
    flag/MigrationFlagServiceTest.java
    provider/TwilioClientTest.java
    provider/InfobipClientTest.java
    stub/TwilioStubControllerTest.java
    stub/InfobipStubControllerTest.java
    metrics/MessagingMetricsTest.java
    service/MessageSendingServiceTest.java
    api/RequestIdFilterTest.java
    api/MessageControllerTest.java
    api/ChaosControllerTest.java
    webhook/WebhookControllerTest.java
    integration/HappyPathIntegrationTest.java
    integration/CircuitBreakerIntegrationTest.java
```

**Precomputed phone numbers** (used throughout tests/demo — the bucketing algorithm is `Math.floorMod(phoneNumber.hashCode(), 100)` compared against `rollout-percentage`; `String.hashCode()` is a JDK-specified stable algorithm, so these bucket the same way on every run):

| Number | Bucket | Provider at 20% rollout |
|---|---|---|
| `+15550005678` | 51 | TWILIO |
| `+19000000060` | 11 | INFOBIP |
| `+19000000061` | 12 | INFOBIP |
| `+19000000062` | 13 | INFOBIP |
| `+19000000063` | 14 | INFOBIP |

---

### Task 1: Project scaffolding

**Files:**
- Create: `pom.xml`
- Create: `src/main/resources/application.yml`
- Create: `src/main/java/com/example/smsgateway/SmsGatewayApplication.java`
- Test: `src/test/java/com/example/smsgateway/SmsGatewayApplicationTests.java`

**Interfaces:**
- Produces: property keys `migration.infobip.rollout-percentage`, `twilio.base-url`, `infobip.base-url`, `resilience4j.circuitbreaker.instances.infobipCircuitBreaker.*`, `management.endpoints.web.exposure.include` — every later task reads these from `application.yml`.

- [ ] **Step 1: Create the directory skeleton**

```bash
mkdir -p src/main/java/com/example/smsgateway/api/dto \
         src/main/java/com/example/smsgateway/provider/dto \
         src/main/java/com/example/smsgateway/flag \
         src/main/java/com/example/smsgateway/service \
         src/main/java/com/example/smsgateway/webhook/dto \
         src/main/java/com/example/smsgateway/stub \
         src/main/java/com/example/smsgateway/metrics \
         src/main/resources \
         src/test/java/com/example/smsgateway/flag \
         src/test/java/com/example/smsgateway/provider \
         src/test/java/com/example/smsgateway/metrics \
         src/test/java/com/example/smsgateway/service \
         src/test/java/com/example/smsgateway/api \
         src/test/java/com/example/smsgateway/webhook \
         src/test/java/com/example/smsgateway/stub \
         src/test/java/com/example/smsgateway/integration \
         scripts
```

- [ ] **Step 2: Write `pom.xml`**

```xml
<?xml version="1.0" encoding="UTF-8"?>
<project xmlns="http://maven.apache.org/POM/4.0.0"
         xmlns:xsi="http://www.w3.org/2001/XMLSchema-instance"
         xsi:schemaLocation="http://maven.apache.org/POM/4.0.0 https://maven.apache.org/xsd/maven-4.0.0.xsd">
  <modelVersion>4.0.0</modelVersion>

  <parent>
    <groupId>org.springframework.boot</groupId>
    <artifactId>spring-boot-starter-parent</artifactId>
    <version>3.3.13</version>
    <relativePath/>
  </parent>

  <groupId>com.example</groupId>
  <artifactId>sms-gateway-migration</artifactId>
  <version>0.1.0</version>
  <name>sms-gateway-migration</name>
  <description>SMS gateway migration demo (Twilio to Infobip)</description>

  <properties>
    <java.version>21</java.version>
    <resilience4j.version>2.4.0</resilience4j.version>
    <wiremock.version>3.13.2</wiremock.version>
  </properties>

  <dependencies>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-web</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-actuator</artifactId>
    </dependency>
    <dependency>
      <groupId>io.github.resilience4j</groupId>
      <artifactId>resilience4j-spring-boot3</artifactId>
      <version>${resilience4j.version}</version>
    </dependency>
    <dependency>
      <groupId>io.github.resilience4j</groupId>
      <artifactId>resilience4j-micrometer</artifactId>
      <version>${resilience4j.version}</version>
    </dependency>
    <dependency>
      <groupId>io.micrometer</groupId>
      <artifactId>micrometer-registry-prometheus</artifactId>
    </dependency>
    <dependency>
      <groupId>org.springframework.boot</groupId>
      <artifactId>spring-boot-starter-test</artifactId>
      <scope>test</scope>
    </dependency>
    <dependency>
      <groupId>org.wiremock</groupId>
      <artifactId>wiremock-standalone</artifactId>
      <version>${wiremock.version}</version>
      <scope>test</scope>
    </dependency>
  </dependencies>

  <build>
    <plugins>
      <plugin>
        <groupId>org.springframework.boot</groupId>
        <artifactId>spring-boot-maven-plugin</artifactId>
      </plugin>
    </plugins>
  </build>
</project>
```

- [ ] **Step 3: Write `src/main/resources/application.yml`**

```yaml
server:
  port: 8080

spring:
  application:
    name: sms-gateway-migration

migration:
  infobip:
    rollout-percentage: 20

twilio:
  base-url: http://localhost:${server.port}/dummy/twilio

infobip:
  base-url: http://localhost:${server.port}/dummy/infobip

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

management:
  endpoints:
    web:
      exposure:
        include: health,metrics,prometheus,circuitbreakers

logging:
  pattern:
    console: "%d{HH:mm:ss.SSS} [%thread] %-5level %logger{36} - [requestId=%X{requestId:-}] %msg%n"
```

- [ ] **Step 4: Write `src/main/java/com/example/smsgateway/SmsGatewayApplication.java`**

```java
package com.example.smsgateway;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class SmsGatewayApplication {

    public static void main(String[] args) {
        SpringApplication.run(SmsGatewayApplication.class, args);
    }
}
```

- [ ] **Step 5: Write the smoke test `src/test/java/com/example/smsgateway/SmsGatewayApplicationTests.java`**

```java
package com.example.smsgateway;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class SmsGatewayApplicationTests {

    @Test
    void contextLoads() {
    }
}
```

- [ ] **Step 6: Run the test to verify the project builds and boots**

Run: `mvn -q test`
Expected: `BUILD SUCCESS`, one test run (`contextLoads`), 0 failures. If dependency resolution fails on a version, check `https://repo1.maven.org/maven2/<group-path>/maven-metadata.xml` for the `<release>` version and update `pom.xml`.

- [ ] **Step 7: Commit**

```bash
git add pom.xml src/main/resources/application.yml src/main/java/com/example/smsgateway/SmsGatewayApplication.java src/test/java/com/example/smsgateway/SmsGatewayApplicationTests.java
git commit -m "Scaffold Spring Boot project for SMS gateway migration demo"
```

---

### Task 2: `MigrationFlagService`

**Files:**
- Create: `src/main/java/com/example/smsgateway/flag/MigrationFlagService.java`
- Test: `src/test/java/com/example/smsgateway/flag/MigrationFlagServiceTest.java`

**Interfaces:**
- Produces: `MigrationFlagService(int rolloutPercentage)` constructor, `enum MigrationFlagService.Provider { TWILIO, INFOBIP }`, `Provider resolveProvider(String destinationNumber)`. `MessageSendingService` (Task 8) and `MessageSendingServiceTest` (Task 8) consume `MigrationFlagService.Provider` and `resolveProvider`.

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.flag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationFlagServiceTest {

    @Test
    void sameNumberAlwaysBucketsTheSameWay() {
        MigrationFlagService service = new MigrationFlagService(20);
        String number = "+15551234567";

        MigrationFlagService.Provider first = service.resolveProvider(number);
        MigrationFlagService.Provider second = service.resolveProvider(number);

        assertThat(first).isEqualTo(second);
    }

    @Test
    void distributionRoughlyMatchesConfiguredPercentage() {
        int rolloutPercentage = 20;
        MigrationFlagService service = new MigrationFlagService(rolloutPercentage);

        int sampleSize = 20_000;
        long infobipCount = 0;
        for (int i = 0; i < sampleSize; i++) {
            String number = "+1555" + String.format("%07d", i);
            if (service.resolveProvider(number) == MigrationFlagService.Provider.INFOBIP) {
                infobipCount++;
            }
        }

        double actualPercentage = (infobipCount * 100.0) / sampleSize;
        assertThat(actualPercentage).isBetween(rolloutPercentage - 2.0, rolloutPercentage + 2.0);
    }

    @Test
    void zeroPercentRolloutAlwaysSelectsTwilio() {
        MigrationFlagService service = new MigrationFlagService(0);
        assertThat(service.resolveProvider("+15551234567")).isEqualTo(MigrationFlagService.Provider.TWILIO);
    }

    @Test
    void hundredPercentRolloutAlwaysSelectsInfobip() {
        MigrationFlagService service = new MigrationFlagService(100);
        assertThat(service.resolveProvider("+15551234567")).isEqualTo(MigrationFlagService.Provider.INFOBIP);
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=MigrationFlagServiceTest`
Expected: FAIL — `MigrationFlagService` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/flag/MigrationFlagService.java`**

```java
package com.example.smsgateway.flag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MigrationFlagService {

    private static final Logger log = LoggerFactory.getLogger(MigrationFlagService.class);
    private static final String FLAG_KEY = "migration-to-infobip";

    private final int rolloutPercentage;

    public MigrationFlagService(@Value("${migration.infobip.rollout-percentage:20}") int rolloutPercentage) {
        this.rolloutPercentage = rolloutPercentage;
    }

    public enum Provider { TWILIO, INFOBIP }

    public Provider resolveProvider(String destinationNumber) {
        int bucket = bucketFor(destinationNumber);
        boolean useInfobip = bucket < rolloutPercentage;
        log.info("flagKey={} key={} bucket={} rolloutPercentage={} result={} reason=PERCENTAGE_ROLLOUT",
                FLAG_KEY, destinationNumber, bucket, rolloutPercentage, useInfobip);
        return useInfobip ? Provider.INFOBIP : Provider.TWILIO;
    }

    static int bucketFor(String destinationNumber) {
        return Math.floorMod(destinationNumber.hashCode(), 100);
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=MigrationFlagServiceTest`
Expected: PASS, 4 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/flag/MigrationFlagService.java src/test/java/com/example/smsgateway/flag/MigrationFlagServiceTest.java
git commit -m "Add sticky percentage-rollout migration flag service"
```

---

### Task 3: Provider core — interface, DTOs, exception

**Files:**
- Create: `src/main/java/com/example/smsgateway/provider/SmsProviderClient.java`
- Create: `src/main/java/com/example/smsgateway/provider/ProviderException.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/SendSmsRequest.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/SendResult.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/TwilioSendResponse.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/InfobipDestination.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/InfobipMessage.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/InfobipSendRequest.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/InfobipStatus.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/InfobipMessageResult.java`
- Create: `src/main/java/com/example/smsgateway/provider/dto/InfobipSendResponse.java`

**Interfaces:**
- Produces: `SmsProviderClient.send(SendSmsRequest)` returning `SendResult`; `SendSmsRequest(String to, String from, String body)`; `SendResult(String provider, String providerMessageId, String status)`; `ProviderException(String message, Throwable cause)` / `ProviderException(String message)`. Tasks 4, 5, 6, 8 consume these exact types.

This task is pure data types and an interface with no branching logic — there is nothing to TDD, so the "test" is a successful compile.

- [ ] **Step 1: Write `SmsProviderClient.java`**

```java
package com.example.smsgateway.provider;

import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;

public interface SmsProviderClient {
    SendResult send(SendSmsRequest request);
}
```

- [ ] **Step 2: Write `ProviderException.java`**

```java
package com.example.smsgateway.provider;

public class ProviderException extends RuntimeException {

    public ProviderException(String message, Throwable cause) {
        super(message, cause);
    }

    public ProviderException(String message) {
        super(message);
    }
}
```

- [ ] **Step 3: Write the `provider/dto` records**

`src/main/java/com/example/smsgateway/provider/dto/SendSmsRequest.java`:
```java
package com.example.smsgateway.provider.dto;

public record SendSmsRequest(String to, String from, String body) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/SendResult.java`:
```java
package com.example.smsgateway.provider.dto;

public record SendResult(String provider, String providerMessageId, String status) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/TwilioSendResponse.java`:
```java
package com.example.smsgateway.provider.dto;

public record TwilioSendResponse(String sid, String status) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/InfobipDestination.java`:
```java
package com.example.smsgateway.provider.dto;

public record InfobipDestination(String to) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/InfobipMessage.java`:
```java
package com.example.smsgateway.provider.dto;

import java.util.List;

public record InfobipMessage(List<InfobipDestination> destinations, String text) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/InfobipSendRequest.java`:
```java
package com.example.smsgateway.provider.dto;

import java.util.List;

public record InfobipSendRequest(List<InfobipMessage> messages) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/InfobipStatus.java`:
```java
package com.example.smsgateway.provider.dto;

public record InfobipStatus(String groupName) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/InfobipMessageResult.java`:
```java
package com.example.smsgateway.provider.dto;

public record InfobipMessageResult(String messageId, InfobipStatus status) {
}
```

`src/main/java/com/example/smsgateway/provider/dto/InfobipSendResponse.java`:
```java
package com.example.smsgateway.provider.dto;

import java.util.List;

public record InfobipSendResponse(List<InfobipMessageResult> messages) {
}
```

- [ ] **Step 4: Compile to verify**

Run: `mvn -q compile`
Expected: `BUILD SUCCESS`.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/provider
git commit -m "Add SmsProviderClient interface, ProviderException, and Twilio/Infobip DTOs"
```

---

### Task 4: Stub provider controllers

**Files:**
- Create: `src/main/java/com/example/smsgateway/stub/TwilioStubController.java`
- Create: `src/main/java/com/example/smsgateway/stub/InfobipStubController.java`
- Test: `src/test/java/com/example/smsgateway/stub/TwilioStubControllerTest.java`
- Test: `src/test/java/com/example/smsgateway/stub/InfobipStubControllerTest.java`

**Interfaces:**
- Consumes: `TwilioSendResponse`, `InfobipSendRequest`, `InfobipSendResponse`, `InfobipMessageResult`, `InfobipStatus` from Task 3.
- Produces: `InfobipStubController.setChaosEnabled(boolean)` / `isChaosEnabled()` — Task 11's `ChaosController` calls `setChaosEnabled`.

- [ ] **Step 1: Write the failing tests**

`src/test/java/com/example/smsgateway/stub/TwilioStubControllerTest.java`:
```java
package com.example.smsgateway.stub;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TwilioStubController.class)
class TwilioStubControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Test
    void returnsQueuedStatusWithTwilioStyleSid() throws Exception {
        mockMvc.perform(post("/dummy/twilio/2010-04-01/Messages.json")
                        .contentType("application/x-www-form-urlencoded")
                        .param("To", "+15551234567")
                        .param("From", "+15005550006")
                        .param("Body", "hello"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("queued"))
                .andExpect(jsonPath("$.sid").value(startsWith("SM")));
    }
}
```

`src/test/java/com/example/smsgateway/stub/InfobipStubControllerTest.java`:
```java
package com.example.smsgateway.stub;

import com.example.smsgateway.provider.dto.InfobipDestination;
import com.example.smsgateway.provider.dto.InfobipMessage;
import com.example.smsgateway.provider.dto.InfobipSendRequest;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(InfobipStubController.class)
class InfobipStubControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private InfobipStubController controller;

    @Autowired
    private ObjectMapper objectMapper;

    private String requestJson() throws Exception {
        InfobipSendRequest request = new InfobipSendRequest(
                List.of(new InfobipMessage(List.of(new InfobipDestination("+15551234567")), "hello")));
        return objectMapper.writeValueAsString(request);
    }

    @Test
    void returnsSuccessResponseWhenChaosDisabled() throws Exception {
        controller.setChaosEnabled(false);

        mockMvc.perform(post("/dummy/infobip/sms/2/text/advanced")
                        .contentType("application/json")
                        .content(requestJson()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.messages[0].status.groupName").value("PENDING_ENROUTE"));
    }

    @Test
    void returns500WhenChaosEnabled() throws Exception {
        controller.setChaosEnabled(true);

        try {
            mockMvc.perform(post("/dummy/infobip/sms/2/text/advanced")
                            .contentType("application/json")
                            .content(requestJson()))
                    .andExpect(status().isInternalServerError());
        } finally {
            controller.setChaosEnabled(false);
        }
    }
}
```

- [ ] **Step 2: Run the tests to verify they fail**

Run: `mvn -q test -Dtest=TwilioStubControllerTest,InfobipStubControllerTest`
Expected: FAIL — controllers do not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/stub/TwilioStubController.java`**

```java
package com.example.smsgateway.stub;

import com.example.smsgateway.provider.dto.TwilioSendResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/dummy/twilio")
public class TwilioStubController {

    @PostMapping(value = "/2010-04-01/Messages.json", consumes = "application/x-www-form-urlencoded")
    public ResponseEntity<TwilioSendResponse> send(@RequestParam("To") String to,
                                                     @RequestParam("From") String from,
                                                     @RequestParam("Body") String body) {
        String sid = "SM" + UUID.randomUUID().toString().replace("-", "");
        return ResponseEntity.ok(new TwilioSendResponse(sid, "queued"));
    }
}
```

- [ ] **Step 4: Write `src/main/java/com/example/smsgateway/stub/InfobipStubController.java`**

```java
package com.example.smsgateway.stub;

import com.example.smsgateway.provider.dto.InfobipMessageResult;
import com.example.smsgateway.provider.dto.InfobipSendRequest;
import com.example.smsgateway.provider.dto.InfobipSendResponse;
import com.example.smsgateway.provider.dto.InfobipStatus;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/dummy/infobip")
public class InfobipStubController {

    private final AtomicBoolean chaosEnabled = new AtomicBoolean(false);

    public void setChaosEnabled(boolean enabled) {
        chaosEnabled.set(enabled);
    }

    public boolean isChaosEnabled() {
        return chaosEnabled.get();
    }

    @PostMapping("/sms/2/text/advanced")
    public ResponseEntity<?> send(@RequestBody InfobipSendRequest request) {
        if (chaosEnabled.get()) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("requestError", Map.of(
                            "serviceException", Map.of(
                                    "messageId", "GENERAL_ERROR",
                                    "text", "Simulated Infobip outage"))));
        }
        String messageId = "IB" + System.nanoTime();
        InfobipMessageResult result = new InfobipMessageResult(messageId, new InfobipStatus("PENDING_ENROUTE"));
        return ResponseEntity.ok(new InfobipSendResponse(List.of(result)));
    }
}
```

- [ ] **Step 5: Run the tests to verify they pass**

Run: `mvn -q test -Dtest=TwilioStubControllerTest,InfobipStubControllerTest`
Expected: PASS, 3 tests.

- [ ] **Step 6: Commit**

```bash
git add src/main/java/com/example/smsgateway/stub src/test/java/com/example/smsgateway/stub
git commit -m "Add in-app Twilio/Infobip stub controllers with chaos toggle"
```

---

### Task 5: `TwilioClient`

**Files:**
- Create: `src/main/java/com/example/smsgateway/provider/TwilioClient.java`
- Test: `src/test/java/com/example/smsgateway/provider/TwilioClientTest.java`

**Interfaces:**
- Consumes: `SmsProviderClient`, `SendSmsRequest`, `SendResult`, `TwilioSendResponse`, `ProviderException` from Task 3.
- Produces: `TwilioClient(RestClient.Builder restClientBuilder, String baseUrl)`, `send(SendSmsRequest)` — consumed by Task 8 (`MessageSendingService`).

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.provider;

import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TwilioClientTest {

    @Test
    void sendPostsTwilioShapedFormAndParsesResponse() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("http://twilio.test/2010-04-01/Messages.json"))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().string("To=%2B15551234567&From=%2B15005550006&Body=hello"))
                .andRespond(withSuccess("{\"sid\":\"SM123\",\"status\":\"queued\"}", MediaType.APPLICATION_JSON));

        TwilioClient client = new TwilioClient(builder, "http://twilio.test");

        SendResult result = client.send(new SendSmsRequest("+15551234567", "+15005550006", "hello"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        assertThat(result.providerMessageId()).isEqualTo("SM123");
        assertThat(result.status()).isEqualTo("queued");
        server.verify();
    }

    @Test
    void wrapsHttpErrorsInProviderException() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("http://twilio.test/2010-04-01/Messages.json"))
                .andRespond(withServerError());

        TwilioClient client = new TwilioClient(builder, "http://twilio.test");

        assertThrows(ProviderException.class,
                () -> client.send(new SendSmsRequest("+15551234567", "+15005550006", "hello")));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=TwilioClientTest`
Expected: FAIL — `TwilioClient` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/provider/TwilioClient.java`**

```java
package com.example.smsgateway.provider;

import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import com.example.smsgateway.provider.dto.TwilioSendResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
public class TwilioClient implements SmsProviderClient {

    private final RestClient restClient;

    public TwilioClient(RestClient.Builder restClientBuilder,
                         @Value("${twilio.base-url}") String baseUrl) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public SendResult send(SendSmsRequest request) {
        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("To", request.to());
        form.add("From", request.from());
        form.add("Body", request.body());

        try {
            TwilioSendResponse response = restClient.post()
                    .uri("/2010-04-01/Messages.json")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(form)
                    .retrieve()
                    .body(TwilioSendResponse.class);
            return new SendResult("TWILIO", response.sid(), response.status());
        } catch (RestClientException e) {
            throw new ProviderException("Twilio send failed", e);
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=TwilioClientTest`
Expected: PASS, 2 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/provider/TwilioClient.java src/test/java/com/example/smsgateway/provider/TwilioClientTest.java
git commit -m "Add TwilioClient posting Twilio-shaped form requests via RestClient"
```

---

### Task 6: `InfobipClient`

**Files:**
- Create: `src/main/java/com/example/smsgateway/provider/InfobipClient.java`
- Test: `src/test/java/com/example/smsgateway/provider/InfobipClientTest.java`

**Interfaces:**
- Consumes: `SmsProviderClient`, `SendSmsRequest`, `SendResult`, `InfobipSendRequest`, `InfobipMessage`, `InfobipDestination`, `InfobipSendResponse`, `ProviderException` from Task 3.
- Produces: `InfobipClient(RestClient.Builder restClientBuilder, String baseUrl)`, `send(SendSmsRequest)` — consumed by Task 8.

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.provider;

import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.springframework.http.HttpMethod.POST;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class InfobipClientTest {

    @Test
    void sendPostsInfobipShapedJsonAndParsesResponse() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("http://infobip.test/sms/2/text/advanced"))
                .andExpect(method(POST))
                .andExpect(content().contentType(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.messages[0].destinations[0].to", Matchers.is("+15551234567")))
                .andExpect(jsonPath("$.messages[0].text", Matchers.is("hello")))
                .andRespond(withSuccess(
                        "{\"messages\":[{\"messageId\":\"IB123\",\"status\":{\"groupName\":\"PENDING_ENROUTE\"}}]}",
                        MediaType.APPLICATION_JSON));

        InfobipClient client = new InfobipClient(builder, "http://infobip.test");

        SendResult result = client.send(new SendSmsRequest("+15551234567", "+15005550006", "hello"));

        assertThat(result.provider()).isEqualTo("INFOBIP");
        assertThat(result.providerMessageId()).isEqualTo("IB123");
        assertThat(result.status()).isEqualTo("PENDING_ENROUTE");
        server.verify();
    }

    @Test
    void wrapsServerErrorsInProviderException() {
        RestClient.Builder builder = RestClient.builder();
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        server.expect(requestTo("http://infobip.test/sms/2/text/advanced"))
                .andRespond(withServerError());

        InfobipClient client = new InfobipClient(builder, "http://infobip.test");

        assertThrows(ProviderException.class,
                () -> client.send(new SendSmsRequest("+15551234567", "+15005550006", "hello")));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=InfobipClientTest`
Expected: FAIL — `InfobipClient` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/provider/InfobipClient.java`**

```java
package com.example.smsgateway.provider;

import com.example.smsgateway.provider.dto.InfobipDestination;
import com.example.smsgateway.provider.dto.InfobipMessage;
import com.example.smsgateway.provider.dto.InfobipMessageResult;
import com.example.smsgateway.provider.dto.InfobipSendRequest;
import com.example.smsgateway.provider.dto.InfobipSendResponse;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.List;

@Component
public class InfobipClient implements SmsProviderClient {

    private final RestClient restClient;

    public InfobipClient(RestClient.Builder restClientBuilder,
                          @Value("${infobip.base-url}") String baseUrl) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public SendResult send(SendSmsRequest request) {
        InfobipSendRequest body = new InfobipSendRequest(List.of(
                new InfobipMessage(List.of(new InfobipDestination(request.to())), request.body())));

        try {
            InfobipSendResponse response = restClient.post()
                    .uri("/sms/2/text/advanced")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .body(InfobipSendResponse.class);
            InfobipMessageResult result = response.messages().get(0);
            return new SendResult("INFOBIP", result.messageId(), result.status().groupName());
        } catch (RestClientException e) {
            throw new ProviderException("Infobip send failed", e);
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=InfobipClientTest`
Expected: PASS, 2 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/provider/InfobipClient.java src/test/java/com/example/smsgateway/provider/InfobipClientTest.java
git commit -m "Add InfobipClient posting Infobip-shaped JSON requests via RestClient"
```

---

### Task 7: `MessagingMetrics`

**Files:**
- Create: `src/main/java/com/example/smsgateway/metrics/MessagingMetrics.java`
- Test: `src/test/java/com/example/smsgateway/metrics/MessagingMetricsTest.java`

**Interfaces:**
- Produces: `MessagingMetrics(MeterRegistry registry)`, `recordAttempt(String provider)`, `recordSuccess(String provider)`, `recordFailure(String provider)`, `recordDuration(String provider, long nanos)`, `recordFallback(String from, String to)`, `recordDeliveryStatus(String provider, String status)` — consumed by Task 8 (`MessageSendingService`) and Task 12 (`WebhookController`).

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class MessagingMetricsTest {

    @Test
    void recordsAttemptsSuccessesFailuresDurationFallbacksAndDeliveryStatus() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MessagingMetrics metrics = new MessagingMetrics(registry);

        metrics.recordAttempt("TWILIO");
        metrics.recordSuccess("TWILIO");
        metrics.recordFailure("INFOBIP");
        metrics.recordDuration("TWILIO", Duration.ofMillis(50).toNanos());
        metrics.recordFallback("INFOBIP", "TWILIO");
        metrics.recordDeliveryStatus("TWILIO", "delivered");

        assertThat(registry.counter("sms.send.attempts", "provider", "TWILIO").count()).isEqualTo(1.0);
        assertThat(registry.counter("sms.send.success", "provider", "TWILIO").count()).isEqualTo(1.0);
        assertThat(registry.counter("sms.send.failure", "provider", "INFOBIP").count()).isEqualTo(1.0);
        assertThat(registry.timer("sms.send.duration", "provider", "TWILIO").count()).isEqualTo(1);
        assertThat(registry.counter("sms.fallback.count", "from", "INFOBIP", "to", "TWILIO").count()).isEqualTo(1.0);
        assertThat(registry.counter("sms.delivery.status", "provider", "TWILIO", "status", "delivered").count())
                .isEqualTo(1.0);
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=MessagingMetricsTest`
Expected: FAIL — `MessagingMetrics` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/metrics/MessagingMetrics.java`**

```java
package com.example.smsgateway.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class MessagingMetrics {

    private final MeterRegistry registry;

    public MessagingMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordAttempt(String provider) {
        registry.counter("sms.send.attempts", "provider", provider).increment();
    }

    public void recordSuccess(String provider) {
        registry.counter("sms.send.success", "provider", provider).increment();
    }

    public void recordFailure(String provider) {
        registry.counter("sms.send.failure", "provider", provider).increment();
    }

    public void recordDuration(String provider, long nanos) {
        registry.timer("sms.send.duration", "provider", provider).record(Duration.ofNanos(nanos));
    }

    public void recordFallback(String from, String to) {
        registry.counter("sms.fallback.count", "from", from, "to", to).increment();
    }

    public void recordDeliveryStatus(String provider, String status) {
        registry.counter("sms.delivery.status", "provider", provider, "status", status).increment();
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=MessagingMetricsTest`
Expected: PASS, 1 test.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/metrics src/test/java/com/example/smsgateway/metrics
git commit -m "Add MessagingMetrics wrapping the Micrometer counters and timer"
```

---

### Task 8: `MessageSendingService` (orchestrator + circuit breaker + fallback)

**Files:**
- Create: `src/main/java/com/example/smsgateway/service/MessageSendingService.java`
- Test: `src/test/java/com/example/smsgateway/service/MessageSendingServiceTest.java`

**Interfaces:**
- Consumes: `MigrationFlagService`/`MigrationFlagService.Provider` (Task 2), `TwilioClient`/`InfobipClient` (Tasks 5, 6), `SendSmsRequest`/`SendResult`/`ProviderException` (Task 3), `MessagingMetrics` (Task 7).
- Produces: `MessageSendingService(MigrationFlagService, TwilioClient, InfobipClient, MessagingMetrics, CircuitBreakerRegistry)`, `send(SendSmsRequest)` returning `SendResult` — consumed by Task 10 (`MessageController`).

**Note on design:** the circuit breaker is applied *programmatically* via `CircuitBreaker.decorateSupplier`, not the `@CircuitBreaker` annotation. The annotation relies on a Spring AOP proxy, which is bypassed on self-invocation (a method on this same service calling another method on `this`) — since the orchestrating `send()` method needs to conditionally wrap only the Infobip call, annotation-based self-invocation would silently skip the breaker. Programmatic decoration sidesteps that entirely and is easier to unit test without a Spring context.

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.service;

import com.example.smsgateway.flag.MigrationFlagService;
import com.example.smsgateway.metrics.MessagingMetrics;
import com.example.smsgateway.provider.InfobipClient;
import com.example.smsgateway.provider.ProviderException;
import com.example.smsgateway.provider.TwilioClient;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MessageSendingServiceTest {

    private MigrationFlagService flagService;
    private TwilioClient twilioClient;
    private InfobipClient infobipClient;
    private MessagingMetrics metrics;
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void setUp() {
        flagService = mock(MigrationFlagService.class);
        twilioClient = mock(TwilioClient.class);
        infobipClient = mock(InfobipClient.class);
        metrics = new MessagingMetrics(new SimpleMeterRegistry());

        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50)
                .permittedNumberOfCallsInHalfOpenState(1)
                .waitDurationInOpenState(Duration.ofSeconds(60))
                .build();
        circuitBreakerRegistry = CircuitBreakerRegistry.of(config);
    }

    private MessageSendingService newService() {
        return new MessageSendingService(flagService, twilioClient, infobipClient, metrics, circuitBreakerRegistry);
    }

    @Test
    void twilioPrimaryPathNeverTouchesTheCircuitBreaker() {
        when(flagService.resolveProvider("+15550005678")).thenReturn(MigrationFlagService.Provider.TWILIO);
        when(twilioClient.send(any())).thenReturn(new SendResult("TWILIO", "SM123", "queued"));

        SendResult result = newService().send(new SendSmsRequest("+15550005678", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        verifyNoInteractions(infobipClient);
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("infobipCircuitBreaker");
        assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void infobipPrimaryHappyPathNeverCallsTwilio() {
        when(flagService.resolveProvider("+19000000060")).thenReturn(MigrationFlagService.Provider.INFOBIP);
        when(infobipClient.send(any())).thenReturn(new SendResult("INFOBIP", "msg-1", "PENDING_ENROUTE"));

        SendResult result = newService().send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("INFOBIP");
        verifyNoInteractions(twilioClient);
    }

    @Test
    void infobipFailureFallsBackToTwilioAndIncrementsFallbackMetric() {
        when(flagService.resolveProvider("+19000000060")).thenReturn(MigrationFlagService.Provider.INFOBIP);
        when(infobipClient.send(any())).thenThrow(new ProviderException("boom", new RuntimeException()));
        when(twilioClient.send(any())).thenReturn(new SendResult("TWILIO", "SM999", "queued"));

        SendResult result = newService().send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        verify(twilioClient).send(any());
    }

    @Test
    void circuitOpensAfterThresholdAndSubsequentCallsSkipInfobipEntirely() {
        when(flagService.resolveProvider("+19000000060")).thenReturn(MigrationFlagService.Provider.INFOBIP);
        when(infobipClient.send(any())).thenThrow(new ProviderException("boom", new RuntimeException()));
        when(twilioClient.send(any())).thenReturn(new SendResult("TWILIO", "SM999", "queued"));

        MessageSendingService service = newService();
        service.send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));
        service.send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("infobipCircuitBreaker");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        clearInvocations(infobipClient);
        SendResult result = service.send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        verifyNoInteractions(infobipClient);
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=MessageSendingServiceTest`
Expected: FAIL — `MessageSendingService` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/service/MessageSendingService.java`**

```java
package com.example.smsgateway.service;

import com.example.smsgateway.flag.MigrationFlagService;
import com.example.smsgateway.metrics.MessagingMetrics;
import com.example.smsgateway.provider.InfobipClient;
import com.example.smsgateway.provider.TwilioClient;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

@Service
public class MessageSendingService {

    private static final Logger log = LoggerFactory.getLogger(MessageSendingService.class);
    static final String CIRCUIT_BREAKER_NAME = "infobipCircuitBreaker";

    private final MigrationFlagService flagService;
    private final TwilioClient twilioClient;
    private final InfobipClient infobipClient;
    private final MessagingMetrics metrics;
    private final CircuitBreaker infobipCircuitBreaker;

    public MessageSendingService(MigrationFlagService flagService,
                                  TwilioClient twilioClient,
                                  InfobipClient infobipClient,
                                  MessagingMetrics metrics,
                                  CircuitBreakerRegistry circuitBreakerRegistry) {
        this.flagService = flagService;
        this.twilioClient = twilioClient;
        this.infobipClient = infobipClient;
        this.metrics = metrics;
        this.infobipCircuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER_NAME);
    }

    public SendResult send(SendSmsRequest request) {
        MigrationFlagService.Provider provider = flagService.resolveProvider(request.to());
        if (provider == MigrationFlagService.Provider.INFOBIP) {
            return sendViaInfobipWithFallback(request);
        }
        return callTwilio(request);
    }

    private SendResult sendViaInfobipWithFallback(SendSmsRequest request) {
        Supplier<SendResult> decorated = CircuitBreaker.decorateSupplier(infobipCircuitBreaker, () -> callInfobip(request));
        try {
            return decorated.get();
        } catch (Exception e) {
            log.warn("event=fallback from=INFOBIP to=TWILIO reason={}", e.toString());
            metrics.recordFallback("INFOBIP", "TWILIO");
            return callTwilio(request);
        }
    }

    private SendResult callInfobip(SendSmsRequest request) {
        MDC.put("provider", "INFOBIP");
        log.info("event=provider-call-attempt provider=INFOBIP to={}", request.to());
        metrics.recordAttempt("INFOBIP");
        long start = System.nanoTime();
        try {
            SendResult result = infobipClient.send(request);
            metrics.recordSuccess("INFOBIP");
            log.info("event=provider-call-result provider=INFOBIP outcome=success status={}", result.status());
            return result;
        } catch (RuntimeException e) {
            metrics.recordFailure("INFOBIP");
            log.warn("event=provider-call-result provider=INFOBIP outcome=failure reason={}", e.toString());
            throw e;
        } finally {
            metrics.recordDuration("INFOBIP", System.nanoTime() - start);
            MDC.remove("provider");
        }
    }

    private SendResult callTwilio(SendSmsRequest request) {
        MDC.put("provider", "TWILIO");
        log.info("event=provider-call-attempt provider=TWILIO to={}", request.to());
        metrics.recordAttempt("TWILIO");
        long start = System.nanoTime();
        try {
            SendResult result = twilioClient.send(request);
            metrics.recordSuccess("TWILIO");
            log.info("event=provider-call-result provider=TWILIO outcome=success status={}", result.status());
            return result;
        } catch (RuntimeException e) {
            metrics.recordFailure("TWILIO");
            log.warn("event=provider-call-result provider=TWILIO outcome=failure reason={}", e.toString());
            throw e;
        } finally {
            metrics.recordDuration("TWILIO", System.nanoTime() - start);
            MDC.remove("provider");
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=MessageSendingServiceTest`
Expected: PASS, 4 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/service src/test/java/com/example/smsgateway/service
git commit -m "Add MessageSendingService orchestrating flag, circuit breaker, and fallback"
```

---

### Task 9: `RequestIdFilter` (MDC `requestId`)

**Files:**
- Create: `src/main/java/com/example/smsgateway/api/RequestIdFilter.java`
- Test: `src/test/java/com/example/smsgateway/api/RequestIdFilterTest.java`

**Interfaces:**
- Produces: `RequestIdFilter.REQUEST_ID_MDC_KEY` (String constant `"requestId"`) — no other task consumes this directly; it's registered as a servlet filter bean automatically via `@Component`.

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.api;

import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;

class RequestIdFilterTest {

    @Test
    void setsAndClearsRequestIdInMdcAroundTheChain() throws Exception {
        RequestIdFilter filter = new RequestIdFilter();
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) ->
                assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNotBlank());

        assertThat(MDC.get(RequestIdFilter.REQUEST_ID_MDC_KEY)).isNull();
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=RequestIdFilterTest`
Expected: FAIL — `RequestIdFilter` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/api/RequestIdFilter.java`**

```java
package com.example.smsgateway.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Component
public class RequestIdFilter extends OncePerRequestFilter {

    public static final String REQUEST_ID_MDC_KEY = "requestId";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        MDC.put(REQUEST_ID_MDC_KEY, UUID.randomUUID().toString());
        try {
            filterChain.doFilter(request, response);
        } finally {
            MDC.remove(REQUEST_ID_MDC_KEY);
        }
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=RequestIdFilterTest`
Expected: PASS, 1 test.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/api/RequestIdFilter.java src/test/java/com/example/smsgateway/api/RequestIdFilterTest.java
git commit -m "Add RequestIdFilter tagging every request with an MDC requestId"
```

---

### Task 10: `MessageController` + API DTOs

**Files:**
- Create: `src/main/java/com/example/smsgateway/api/dto/SendMessageRequest.java`
- Create: `src/main/java/com/example/smsgateway/api/dto/SendMessageResponse.java`
- Create: `src/main/java/com/example/smsgateway/api/MessageController.java`
- Test: `src/test/java/com/example/smsgateway/api/MessageControllerTest.java`

**Interfaces:**
- Consumes: `MessageSendingService.send(SendSmsRequest)` (Task 8), `SendResult` (Task 3).
- Produces: `POST /api/v1/messages` accepting `SendMessageRequest(String to, String from, String body)`, returning `SendMessageResponse(String provider, String providerMessageId, String status)`.

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.api;

import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.service.MessageSendingService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MessageController.class)
class MessageControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MessageSendingService messageSendingService;

    @Test
    void sendsMessageAndReturnsProviderResult() throws Exception {
        when(messageSendingService.send(any())).thenReturn(new SendResult("TWILIO", "SM123", "queued"));

        mockMvc.perform(post("/api/v1/messages")
                        .contentType("application/json")
                        .content("{\"to\":\"+15550005678\",\"from\":\"+15005550006\",\"body\":\"hi\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provider").value("TWILIO"))
                .andExpect(jsonPath("$.providerMessageId").value("SM123"))
                .andExpect(jsonPath("$.status").value("queued"));
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=MessageControllerTest`
Expected: FAIL — `MessageController` does not exist (compile error).

- [ ] **Step 3: Write the API DTOs and `MessageController`**

`src/main/java/com/example/smsgateway/api/dto/SendMessageRequest.java`:
```java
package com.example.smsgateway.api.dto;

public record SendMessageRequest(String to, String from, String body) {
}
```

`src/main/java/com/example/smsgateway/api/dto/SendMessageResponse.java`:
```java
package com.example.smsgateway.api.dto;

public record SendMessageResponse(String provider, String providerMessageId, String status) {
}
```

`src/main/java/com/example/smsgateway/api/MessageController.java`:
```java
package com.example.smsgateway.api;

import com.example.smsgateway.api.dto.SendMessageRequest;
import com.example.smsgateway.api.dto.SendMessageResponse;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import com.example.smsgateway.service.MessageSendingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/messages")
public class MessageController {

    private final MessageSendingService messageSendingService;

    public MessageController(MessageSendingService messageSendingService) {
        this.messageSendingService = messageSendingService;
    }

    @PostMapping
    public ResponseEntity<SendMessageResponse> send(@RequestBody SendMessageRequest request) {
        SendResult result = messageSendingService.send(
                new SendSmsRequest(request.to(), request.from(), request.body()));
        return ResponseEntity.ok(new SendMessageResponse(result.provider(), result.providerMessageId(), result.status()));
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=MessageControllerTest`
Expected: PASS, 1 test.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/api/dto src/main/java/com/example/smsgateway/api/MessageController.java src/test/java/com/example/smsgateway/api/MessageControllerTest.java
git commit -m "Add POST /api/v1/messages endpoint"
```

---

### Task 11: `ChaosController`

**Files:**
- Create: `src/main/java/com/example/smsgateway/api/ChaosController.java`
- Test: `src/test/java/com/example/smsgateway/api/ChaosControllerTest.java`

**Interfaces:**
- Consumes: `InfobipStubController.setChaosEnabled(boolean)` (Task 4).
- Produces: `POST /api/v1/admin/chaos/infobip?enabled=true|false`.

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.api;

import com.example.smsgateway.stub.InfobipStubController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ChaosController.class)
class ChaosControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private InfobipStubController infobipStubController;

    @Test
    void enablingChaosTogglesTheStub() throws Exception {
        mockMvc.perform(post("/api/v1/admin/chaos/infobip").param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.infobipChaosEnabled").value(true));

        verify(infobipStubController).setChaosEnabled(true);
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=ChaosControllerTest`
Expected: FAIL — `ChaosController` does not exist (compile error).

- [ ] **Step 3: Write `src/main/java/com/example/smsgateway/api/ChaosController.java`**

```java
package com.example.smsgateway.api;

import com.example.smsgateway.stub.InfobipStubController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/chaos")
public class ChaosController {

    private final InfobipStubController infobipStubController;

    public ChaosController(InfobipStubController infobipStubController) {
        this.infobipStubController = infobipStubController;
    }

    @PostMapping("/infobip")
    public ResponseEntity<Map<String, Boolean>> setInfobipChaos(@RequestParam boolean enabled) {
        infobipStubController.setChaosEnabled(enabled);
        return ResponseEntity.ok(Map.of("infobipChaosEnabled", enabled));
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=ChaosControllerTest`
Expected: PASS, 1 test.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/api/ChaosController.java src/test/java/com/example/smsgateway/api/ChaosControllerTest.java
git commit -m "Add chaos toggle endpoint for simulating an Infobip outage"
```

---

### Task 12: `WebhookController` + webhook DTOs

**Files:**
- Create: `src/main/java/com/example/smsgateway/webhook/dto/DeliveryStatusEvent.java`
- Create: `src/main/java/com/example/smsgateway/webhook/dto/InfobipWebhookStatus.java`
- Create: `src/main/java/com/example/smsgateway/webhook/dto/InfobipWebhookResult.java`
- Create: `src/main/java/com/example/smsgateway/webhook/dto/InfobipWebhookRequest.java`
- Create: `src/main/java/com/example/smsgateway/webhook/WebhookController.java`
- Test: `src/test/java/com/example/smsgateway/webhook/WebhookControllerTest.java`

**Interfaces:**
- Consumes: `MessagingMetrics.recordDeliveryStatus(String, String)` (Task 7).
- Produces: `POST /api/v1/webhooks/twilio` (form: `MessageSid`, `MessageStatus`), `POST /api/v1/webhooks/infobip` (JSON: `results[].messageId`, `results[].status.groupName`).

- [ ] **Step 1: Write the failing test**

```java
package com.example.smsgateway.webhook;

import com.example.smsgateway.metrics.MessagingMetrics;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(WebhookController.class)
class WebhookControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private MessagingMetrics metrics;

    @Test
    void normalizesTwilioWebhookShape() throws Exception {
        mockMvc.perform(post("/api/v1/webhooks/twilio")
                        .contentType("application/x-www-form-urlencoded")
                        .param("MessageSid", "SM123")
                        .param("MessageStatus", "delivered"))
                .andExpect(status().isOk());

        verify(metrics).recordDeliveryStatus("TWILIO", "delivered");
    }

    @Test
    void normalizesInfobipWebhookShape() throws Exception {
        String body = "{\"results\":[{\"messageId\":\"IB123\",\"status\":{\"groupName\":\"DELIVERED\"}}]}";

        mockMvc.perform(post("/api/v1/webhooks/infobip")
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk());

        verify(metrics).recordDeliveryStatus("INFOBIP", "DELIVERED");
    }
}
```

- [ ] **Step 2: Run the test to verify it fails**

Run: `mvn -q test -Dtest=WebhookControllerTest`
Expected: FAIL — `WebhookController` does not exist (compile error).

- [ ] **Step 3: Write the webhook DTOs and `WebhookController`**

`src/main/java/com/example/smsgateway/webhook/dto/DeliveryStatusEvent.java`:
```java
package com.example.smsgateway.webhook.dto;

import java.time.Instant;

public record DeliveryStatusEvent(String messageId, String status, String provider, Instant timestamp) {
}
```

`src/main/java/com/example/smsgateway/webhook/dto/InfobipWebhookStatus.java`:
```java
package com.example.smsgateway.webhook.dto;

public record InfobipWebhookStatus(String groupName) {
}
```

`src/main/java/com/example/smsgateway/webhook/dto/InfobipWebhookResult.java`:
```java
package com.example.smsgateway.webhook.dto;

public record InfobipWebhookResult(String messageId, InfobipWebhookStatus status) {
}
```

`src/main/java/com/example/smsgateway/webhook/dto/InfobipWebhookRequest.java`:
```java
package com.example.smsgateway.webhook.dto;

import java.util.List;

public record InfobipWebhookRequest(List<InfobipWebhookResult> results) {
}
```

`src/main/java/com/example/smsgateway/webhook/WebhookController.java`:
```java
package com.example.smsgateway.webhook;

import com.example.smsgateway.metrics.MessagingMetrics;
import com.example.smsgateway.webhook.dto.DeliveryStatusEvent;
import com.example.smsgateway.webhook.dto.InfobipWebhookRequest;
import com.example.smsgateway.webhook.dto.InfobipWebhookResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);

    private final MessagingMetrics metrics;

    public WebhookController(MessagingMetrics metrics) {
        this.metrics = metrics;
    }

    @PostMapping(value = "/twilio", consumes = "application/x-www-form-urlencoded")
    public ResponseEntity<Void> twilioWebhook(@RequestParam("MessageSid") String messageSid,
                                                @RequestParam("MessageStatus") String messageStatus) {
        logAndRecord(new DeliveryStatusEvent(messageSid, messageStatus, "TWILIO", Instant.now()));
        return ResponseEntity.ok().build();
    }

    @PostMapping("/infobip")
    public ResponseEntity<Void> infobipWebhook(@RequestBody InfobipWebhookRequest request) {
        for (InfobipWebhookResult result : request.results()) {
            logAndRecord(new DeliveryStatusEvent(
                    result.messageId(), result.status().groupName(), "INFOBIP", Instant.now()));
        }
        return ResponseEntity.ok().build();
    }

    private void logAndRecord(DeliveryStatusEvent event) {
        log.info("event=delivery-status provider={} messageId={} status={}",
                event.provider(), event.messageId(), event.status());
        metrics.recordDeliveryStatus(event.provider(), event.status());
    }
}
```

- [ ] **Step 4: Run the test to verify it passes**

Run: `mvn -q test -Dtest=WebhookControllerTest`
Expected: PASS, 2 tests.

- [ ] **Step 5: Commit**

```bash
git add src/main/java/com/example/smsgateway/webhook src/test/java/com/example/smsgateway/webhook
git commit -m "Add webhook endpoints normalizing Twilio and Infobip delivery callbacks"
```

---

### Task 13: Integration test — happy path over real HTTP (WireMock)

**Files:**
- Test: `src/test/java/com/example/smsgateway/integration/HappyPathIntegrationTest.java`

**Interfaces:**
- Consumes: the full running application (`MessageController`, `WebhookController`) via `TestRestTemplate`; overrides `twilio.base-url`/`infobip.base-url` to point at WireMock.

- [ ] **Step 1: Write the test**

```java
package com.example.smsgateway.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.util.LinkedMultiValueMap;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class HappyPathIntegrationTest {

    private static WireMockServer twilioMock;
    private static WireMockServer infobipMock;

    @Autowired
    private TestRestTemplate restTemplate;

    @BeforeAll
    static void startWireMock() {
        twilioMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        infobipMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        twilioMock.start();
        infobipMock.start();
    }

    @AfterAll
    static void stopWireMock() {
        twilioMock.stop();
        infobipMock.stop();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("twilio.base-url", () -> "http://localhost:" + twilioMock.port());
        registry.add("infobip.base-url", () -> "http://localhost:" + infobipMock.port());
    }

    @Test
    void numberBucketedToTwilioHitsTwilioWireMock() {
        twilioMock.resetAll();
        stubFor(post(urlEqualTo("/2010-04-01/Messages.json"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"sid\":\"SM123\",\"status\":\"queued\"}")));

        ResponseEntity<String> response = sendTo("+15550005678");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"provider\":\"TWILIO\"");
        twilioMock.verify(1, postRequestedFor(urlEqualTo("/2010-04-01/Messages.json")));
    }

    @Test
    void numberBucketedToInfobipHitsInfobipWireMock() {
        infobipMock.resetAll();
        stubFor(post(urlEqualTo("/sms/2/text/advanced"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"messages\":[{\"messageId\":\"IB123\",\"status\":{\"groupName\":\"PENDING_ENROUTE\"}}]}")));

        ResponseEntity<String> response = sendTo("+19000000060");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).contains("\"provider\":\"INFOBIP\"");
        infobipMock.verify(1, postRequestedFor(urlEqualTo("/sms/2/text/advanced")));
    }

    @Test
    void twilioWebhookIsAcceptedAndNormalized() {
        LinkedMultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("MessageSid", "SM999");
        form.add("MessageStatus", "delivered");
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_FORM_URLENCODED);

        ResponseEntity<Void> response = restTemplate.postForEntity(
                "/api/v1/webhooks/twilio", new HttpEntity<>(form, headers), Void.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    @Test
    void infobipWebhookIsAcceptedAndNormalized() {
        String body = "{\"results\":[{\"messageId\":\"IB999\",\"status\":{\"groupName\":\"DELIVERED\"}}]}";

        ResponseEntity<Void> response = restTemplate.postForEntity(
                "/api/v1/webhooks/infobip", jsonRequest(body), Void.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    }

    private ResponseEntity<String> sendTo(String destination) {
        String body = "{\"to\":\"" + destination + "\",\"from\":\"+15005550006\",\"body\":\"hi\"}";
        return restTemplate.postForEntity("/api/v1/messages", jsonRequest(body), String.class);
    }

    private HttpEntity<String> jsonRequest(String body) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return new HttpEntity<>(body, headers);
    }
}
```

- [ ] **Step 2: Run the test**

Run: `mvn -q test -Dtest=HappyPathIntegrationTest`
Expected: PASS, 4 tests. (This is a proving test over real HTTP, not TDD-first, since it only exercises components already built in Tasks 1–12; there is no new production code to make it pass.)

- [ ] **Step 3: Commit**

```bash
git add src/test/java/com/example/smsgateway/integration/HappyPathIntegrationTest.java
git commit -m "Add WireMock-backed integration test for the happy path and webhooks"
```

---

### Task 14: Integration test — circuit breaker trip, fallback, and recovery

**Files:**
- Test: `src/test/java/com/example/smsgateway/integration/CircuitBreakerIntegrationTest.java`

**Interfaces:**
- Consumes: the full running application via `TestRestTemplate`; overrides `resilience4j.circuitbreaker.instances.infobipCircuitBreaker.*` to trip and recover quickly within a test.

- [ ] **Step 1: Write the test**

```java
package com.example.smsgateway.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "resilience4j.circuitbreaker.instances.infobipCircuitBreaker.sliding-window-size=4",
        "resilience4j.circuitbreaker.instances.infobipCircuitBreaker.minimum-number-of-calls=4",
        "resilience4j.circuitbreaker.instances.infobipCircuitBreaker.failure-rate-threshold=50",
        "resilience4j.circuitbreaker.instances.infobipCircuitBreaker.wait-duration-in-open-state=2s",
        "resilience4j.circuitbreaker.instances.infobipCircuitBreaker.permitted-number-of-calls-in-half-open-state=2",
        "resilience4j.circuitbreaker.instances.infobipCircuitBreaker.automatic-transition-from-open-to-half-open-enabled=true"
})
class CircuitBreakerIntegrationTest {

    private static final String INFOBIP_DESTINATION = "+19000000060";

    private static WireMockServer twilioMock;
    private static WireMockServer infobipMock;

    @Autowired
    private TestRestTemplate restTemplate;

    @BeforeAll
    static void startWireMock() {
        twilioMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        infobipMock = new WireMockServer(WireMockConfiguration.options().dynamicPort());
        twilioMock.start();
        infobipMock.start();
    }

    @AfterAll
    static void stopWireMock() {
        twilioMock.stop();
        infobipMock.stop();
    }

    @DynamicPropertySource
    static void registerProperties(DynamicPropertyRegistry registry) {
        registry.add("twilio.base-url", () -> "http://localhost:" + twilioMock.port());
        registry.add("infobip.base-url", () -> "http://localhost:" + infobipMock.port());
    }

    @BeforeEach
    void resetStubs() {
        twilioMock.resetAll();
        infobipMock.resetAll();
        stubFor(post(urlEqualTo("/2010-04-01/Messages.json"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"sid\":\"SM123\",\"status\":\"queued\"}")));
    }

    @Test
    void repeatedInfobipFailuresTripBreakerAndFallBackToTwilioWithoutCallingInfobipAgain() {
        stubFor(post(urlEqualTo("/sms/2/text/advanced"))
                .willReturn(aResponse().withStatus(500)));

        for (int i = 0; i < 4; i++) {
            ResponseEntity<String> response = sendTo(INFOBIP_DESTINATION);
            assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
            assertThat(response.getBody()).contains("\"provider\":\"TWILIO\"");
        }
        infobipMock.verify(4, postRequestedFor(urlEqualTo("/sms/2/text/advanced")));

        infobipMock.resetRequests();
        ResponseEntity<String> whileOpen = sendTo(INFOBIP_DESTINATION);

        assertThat(whileOpen.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(whileOpen.getBody()).contains("\"provider\":\"TWILIO\"");
        infobipMock.verify(0, postRequestedFor(urlEqualTo("/sms/2/text/advanced")));
    }

    @Test
    void breakerRecoversToInfobipAfterWaitDurationOnceProviderIsHealthyAgain() throws InterruptedException {
        stubFor(post(urlEqualTo("/sms/2/text/advanced"))
                .willReturn(aResponse().withStatus(500)));

        for (int i = 0; i < 4; i++) {
            sendTo(INFOBIP_DESTINATION);
        }

        stubFor(post(urlEqualTo("/sms/2/text/advanced"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"messages\":[{\"messageId\":\"IB123\",\"status\":{\"groupName\":\"PENDING_ENROUTE\"}}]}")));

        Thread.sleep(2500);

        ResponseEntity<String> recovered = sendTo(INFOBIP_DESTINATION);

        assertThat(recovered.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(recovered.getBody()).contains("\"provider\":\"INFOBIP\"");
    }

    private ResponseEntity<String> sendTo(String destination) {
        String body = "{\"to\":\"" + destination + "\",\"from\":\"+15005550006\",\"body\":\"hi\"}";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        return restTemplate.postForEntity("/api/v1/messages", new HttpEntity<>(body, headers), String.class);
    }
}
```

- [ ] **Step 2: Run the test**

Run: `mvn -q test -Dtest=CircuitBreakerIntegrationTest`
Expected: PASS, 2 tests. (This proves Task 8's circuit-breaker wiring end-to-end over real HTTP; no new production code.)

- [ ] **Step 3: Commit**

```bash
git add src/test/java/com/example/smsgateway/integration/CircuitBreakerIntegrationTest.java
git commit -m "Add integration test proving circuit breaker trip, fallback, and recovery"
```

---

### Task 15: `scripts/demo.sh`

**Files:**
- Create: `scripts/demo.sh`

**Interfaces:**
- Consumes: the running application on `http://localhost:8080` (default `server.port` from Task 1's `application.yml`).

- [ ] **Step 1: Write `scripts/demo.sh`**

```bash
#!/usr/bin/env bash
set -euo pipefail

BASE_URL="http://localhost:8080"

send_message() {
  local to="$1"
  local label="$2"
  echo "-> sending to ${to} (${label})"
  curl -s -X POST "${BASE_URL}/api/v1/messages" \
    -H "Content-Type: application/json" \
    -d "{\"to\":\"${to}\",\"from\":\"+15005550006\",\"body\":\"Hello from the migration demo\"}"
  echo
}

echo "=== SMS Gateway Migration Demo ==="
echo
echo "--- Step 1: baseline traffic (default 20% rollout to Infobip) ---"
send_message "+15550005678" "buckets to TWILIO"
send_message "+19000000060" "buckets to INFOBIP"
send_message "+19000000061" "buckets to INFOBIP"
echo

echo "--- Step 2: enabling Infobip chaos (simulated outage) ---"
curl -s -X POST "${BASE_URL}/api/v1/admin/chaos/infobip?enabled=true"
echo
echo

echo "--- Step 3: sending Infobip-bucketed traffic; watch it fail over to Twilio ---"
for number in "+19000000060" "+19000000061" "+19000000062" "+19000000063"; do
  send_message "${number}" "forced to INFOBIP, chaos ON"
done
echo

echo "--- Step 4: circuit breaker state (should be OPEN) ---"
curl -s "${BASE_URL}/actuator/circuitbreakers"
echo
echo

echo "--- Step 5: relevant metrics ---"
echo "sms.send.attempts:"
curl -s "${BASE_URL}/actuator/metrics/sms.send.attempts"
echo
echo "sms.fallback.count:"
curl -s "${BASE_URL}/actuator/metrics/sms.fallback.count"
echo
echo

echo "--- Step 6: disabling Infobip chaos (provider recovers) ---"
curl -s -X POST "${BASE_URL}/api/v1/admin/chaos/infobip?enabled=false"
echo
echo

echo "--- Step 7: waiting for wait-duration-in-open-state (10s) to elapse ---"
sleep 11

echo "--- Step 8: sending recovery traffic (breaker should go half-open -> closed) ---"
send_message "+19000000060" "forced to INFOBIP, chaos OFF, recovery"
send_message "+19000000061" "forced to INFOBIP, chaos OFF, recovery"
send_message "+19000000062" "forced to INFOBIP, chaos OFF, recovery"
echo

echo "--- Step 9: final circuit breaker state (should be CLOSED) ---"
curl -s "${BASE_URL}/actuator/circuitbreakers"
echo
echo

echo "Demo complete."
```

- [ ] **Step 2: Make it executable**

```bash
chmod +x scripts/demo.sh
```

- [ ] **Step 3: Verify it runs against the live app**

```bash
mvn -q spring-boot:run &
APP_PID=$!
sleep 8
./scripts/demo.sh
kill $APP_PID
```

Expected: the script runs to completion; step 3's output shows `"provider":"TWILIO"` for all four sends while chaos is on; step 4's circuit breaker output shows `"state":"OPEN"`; step 9's shows `"state":"CLOSED"` (or `"HALF_OPEN"` transitioning to `CLOSED"` on the last call).

- [ ] **Step 4: Commit**

```bash
git add scripts/demo.sh
git commit -m "Add curl walkthrough script demonstrating the full migration flow"
```

---

### Task 16: Full-suite verification

**Files:** none (verification only).

- [ ] **Step 1: Run the entire test suite**

Run: `mvn -q clean verify`
Expected: `BUILD SUCCESS`, all unit and integration tests pass (Tasks 2, 4–14).

- [ ] **Step 2: Package and confirm the jar runs**

```bash
mvn -q -DskipTests package
java -jar target/sms-gateway-migration-0.1.0.jar &
APP_PID=$!
sleep 8
curl -s http://localhost:8080/actuator/health
echo
kill $APP_PID
```

Expected: health check returns `{"status":"UP"}` (or similar with `UP` status).

- [ ] **Step 3: Re-run the demo script end-to-end one more time as a final check**

```bash
mvn -q spring-boot:run &
APP_PID=$!
sleep 8
./scripts/demo.sh
kill $APP_PID
```

Expected: same as Task 15 Step 3.

No commit for this task — it's verification of work already committed in Tasks 1–15.

---

## Self-Review Notes

- **Spec coverage:** every section of the design doc maps to a task — stack/layout (Task 1), `SmsProviderClient`/Twilio/Infobip shapes (Tasks 3, 5, 6), stub servers + chaos (Tasks 4, 11), `MigrationFlagService` (Task 2), `MessageSendingService` orchestration + circuit breaker + fallback (Task 8), webhooks (Task 12), metrics (Task 7, wired into Tasks 8 and 12), logging/MDC (Tasks 2, 8, 9), configuration (Task 1), unit tests (Tasks 2, 8), integration tests (Tasks 13, 14), `scripts/demo.sh` (Task 15).
- **Type consistency:** `SendSmsRequest`, `SendResult`, `MigrationFlagService.Provider`, and `MessagingMetrics`'s method names are defined once in Tasks 2/3/7 and reused with identical signatures in every later task that consumes them.
- **No placeholders:** every step contains complete, runnable code or an exact command with expected output.

---

## Execution Handoff

Two execution options:

**1. Subagent-Driven (recommended)** — I dispatch a fresh subagent per task, review between tasks, fast iteration.

**2. Inline Execution** — Execute tasks in this session using executing-plans, batch execution with checkpoints.

Which approach?
