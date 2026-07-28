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
