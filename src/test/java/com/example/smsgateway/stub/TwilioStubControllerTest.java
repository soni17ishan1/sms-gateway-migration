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
