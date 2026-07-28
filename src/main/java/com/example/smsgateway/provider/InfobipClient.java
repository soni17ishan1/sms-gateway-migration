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
