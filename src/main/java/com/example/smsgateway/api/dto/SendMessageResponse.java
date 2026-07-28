package com.example.smsgateway.api.dto;

public record SendMessageResponse(String provider, String providerMessageId, String status) {
}
