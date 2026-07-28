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
        twilioMock.stubFor(post(urlEqualTo("/2010-04-01/Messages.json"))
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
        infobipMock.stubFor(post(urlEqualTo("/sms/2/text/advanced"))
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
