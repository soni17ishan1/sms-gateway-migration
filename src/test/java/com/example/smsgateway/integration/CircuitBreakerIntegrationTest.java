package com.example.smsgateway.integration;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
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

    @Autowired
    private CircuitBreakerRegistry circuitBreakerRegistry;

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
        // The Spring context (and its CircuitBreakerRegistry singleton) is shared across
        // test methods in this class, so the breaker's state otherwise leaks between tests.
        // Use transitionToClosedState() rather than reset(): both clear counters and force
        // CLOSED, but only transitionToClosedState() routes through resilience4j's internal
        // stateTransition() helper, which invokes preTransitionHook() on whatever state the
        // breaker is currently in. That matters because OpenState.preTransitionHook() is what
        // cancels a pending scheduled auto-transition-to-half-open task; reset() bypasses it,
        // so a still-live scheduled task from a previous test (if it left the breaker OPEN)
        // could fire mid-test here. transitionToClosedState() cancels it first, giving genuine
        // isolation between test methods instead of a coincidentally-timing-benign one.
        circuitBreakerRegistry.circuitBreaker("infobipCircuitBreaker").transitionToClosedState();

        twilioMock.resetAll();
        infobipMock.resetAll();
        twilioMock.stubFor(post(urlEqualTo("/2010-04-01/Messages.json"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"sid\":\"SM123\",\"status\":\"queued\"}")));
    }

    @Test
    void repeatedInfobipFailuresTripBreakerAndFallBackToTwilioWithoutCallingInfobipAgain() {
        infobipMock.stubFor(post(urlEqualTo("/sms/2/text/advanced"))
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
        infobipMock.stubFor(post(urlEqualTo("/sms/2/text/advanced"))
                .willReturn(aResponse().withStatus(500)));

        for (int i = 0; i < 4; i++) {
            sendTo(INFOBIP_DESTINATION);
        }

        infobipMock.stubFor(post(urlEqualTo("/sms/2/text/advanced"))
                .willReturn(aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json")
                        .withBody("{\"messages\":[{\"messageId\":\"IB123\",\"status\":{\"groupName\":\"PENDING_ENROUTE\"}}]}")));

        Thread.sleep(3000);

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
