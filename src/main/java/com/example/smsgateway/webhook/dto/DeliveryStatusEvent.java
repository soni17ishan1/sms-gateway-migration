package com.example.smsgateway.webhook.dto;

import java.time.Instant;

public record DeliveryStatusEvent(String messageId, String status, String provider, Instant timestamp) {
}
