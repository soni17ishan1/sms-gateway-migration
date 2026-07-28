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
