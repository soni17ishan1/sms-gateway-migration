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
