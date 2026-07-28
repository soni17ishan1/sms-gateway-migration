package com.example.smsgateway.provider.dto;

import java.util.List;

public record InfobipSendResponse(List<InfobipMessageResult> messages) {
}
