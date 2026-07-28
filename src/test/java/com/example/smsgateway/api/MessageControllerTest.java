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
