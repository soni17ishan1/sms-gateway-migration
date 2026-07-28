package com.example.smsgateway.provider.dto;

import java.util.List;

public record InfobipMessage(List<InfobipDestination> destinations, String text) {
}
