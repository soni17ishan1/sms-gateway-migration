package com.example.smsgateway.api;

import com.example.smsgateway.stub.InfobipStubController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ChaosController.class)
class ChaosControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private InfobipStubController infobipStubController;

    @Test
    void enablingChaosTogglesTheStub() throws Exception {
        mockMvc.perform(post("/api/v1/admin/chaos/infobip").param("enabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.infobipChaosEnabled").value(true));

        verify(infobipStubController).setChaosEnabled(true);
    }
}
