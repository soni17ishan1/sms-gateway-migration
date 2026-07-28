package com.example.smsgateway.api.dto;

public record SendMessageRequest(String to, String from, String body) {
}
