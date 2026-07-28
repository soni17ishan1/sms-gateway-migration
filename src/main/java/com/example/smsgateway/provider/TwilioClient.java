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
import org.springframework.web.util.UriUtils;

import java.nio.charset.StandardCharsets;

@Component
public class TwilioClient implements SmsProviderClient {

    private final RestClient restClient;

    public TwilioClient(RestClient.Builder restClientBuilder,
                         @Value("${twilio.base-url}") String baseUrl) {
        this.restClient = restClientBuilder.baseUrl(baseUrl).build();
    }

    @Override
    public SendResult send(SendSmsRequest request) {
        // Build the form-encoded body using full percent-encoding
        String body = "To=" + UriUtils.encode(request.to(), StandardCharsets.UTF_8) +
                      "&From=" + UriUtils.encode(request.from(), StandardCharsets.UTF_8) +
                      "&Body=" + UriUtils.encode(request.body(), StandardCharsets.UTF_8);

        try {
            TwilioSendResponse response = restClient.post()
                    .uri("/2010-04-01/Messages.json")
                    .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                    .body(body)
                    .retrieve()
                    .body(TwilioSendResponse.class);
            return new SendResult("TWILIO", response.sid(), response.status());
        } catch (RestClientException e) {
            throw new ProviderException("Twilio send failed", e);
        }
    }
}
