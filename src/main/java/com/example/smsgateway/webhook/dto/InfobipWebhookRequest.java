package com.example.smsgateway.webhook.dto;

import java.util.List;

public record InfobipWebhookRequest(List<InfobipWebhookResult> results) {
}
