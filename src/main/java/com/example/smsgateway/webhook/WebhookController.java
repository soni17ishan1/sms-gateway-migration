package com.example.smsgateway.webhook;

import com.example.smsgateway.metrics.MessagingMetrics;
import com.example.smsgateway.webhook.dto.DeliveryStatusEvent;
import com.example.smsgateway.webhook.dto.InfobipWebhookRequest;
import com.example.smsgateway.webhook.dto.InfobipWebhookResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;

@RestController
@RequestMapping("/api/v1/webhooks")
public class WebhookController {

    private static final Logger log = LoggerFactory.getLogger(WebhookController.class);

    private final MessagingMetrics metrics;

    public WebhookController(MessagingMetrics metrics) {
        this.metrics = metrics;
    }

    @PostMapping(value = "/twilio", consumes = "application/x-www-form-urlencoded")
    public ResponseEntity<Void> twilioWebhook(@RequestParam("MessageSid") String messageSid,
                                                @RequestParam("MessageStatus") String messageStatus) {
        logAndRecord(new DeliveryStatusEvent(messageSid, messageStatus, "TWILIO", Instant.now()));
        return ResponseEntity.ok().build();
    }

    @PostMapping("/infobip")
    public ResponseEntity<Void> infobipWebhook(@RequestBody InfobipWebhookRequest request) {
        for (InfobipWebhookResult result : request.results()) {
            logAndRecord(new DeliveryStatusEvent(
                    result.messageId(), result.status().groupName(), "INFOBIP", Instant.now()));
        }
        return ResponseEntity.ok().build();
    }

    private void logAndRecord(DeliveryStatusEvent event) {
        log.info("event=delivery-status provider={} messageId={} status={}",
                event.provider(), event.messageId(), event.status());
        metrics.recordDeliveryStatus(event.provider(), event.status());
    }
}
