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
