package com.example.smsgateway.provider.dto;

import java.util.List;

public record InfobipSendRequest(List<InfobipMessage> messages) {
}
