package com.example.smsgateway.provider.dto;

public record SendSmsRequest(String to, String from, String body) {
}
