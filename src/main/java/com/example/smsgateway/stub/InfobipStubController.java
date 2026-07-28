package com.example.smsgateway.stub;

import com.example.smsgateway.provider.dto.InfobipMessageResult;
import com.example.smsgateway.provider.dto.InfobipSendRequest;
import com.example.smsgateway.provider.dto.InfobipSendResponse;
import com.example.smsgateway.provider.dto.InfobipStatus;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

@RestController
@RequestMapping("/dummy/infobip")
public class InfobipStubController {

    private final AtomicBoolean chaosEnabled = new AtomicBoolean(false);

    public void setChaosEnabled(boolean enabled) {
        chaosEnabled.set(enabled);
    }

    public boolean isChaosEnabled() {
        return chaosEnabled.get();
    }

    @PostMapping("/sms/2/text/advanced")
    public ResponseEntity<?> send(@RequestBody InfobipSendRequest request) {
        if (chaosEnabled.get()) {
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                    .body(Map.of("requestError", Map.of(
                            "serviceException", Map.of(
                                    "messageId", "GENERAL_ERROR",
                                    "text", "Simulated Infobip outage"))));
        }
        String messageId = "IB" + System.nanoTime();
        InfobipMessageResult result = new InfobipMessageResult(messageId, new InfobipStatus("PENDING_ENROUTE"));
        return ResponseEntity.ok(new InfobipSendResponse(List.of(result)));
    }
}
