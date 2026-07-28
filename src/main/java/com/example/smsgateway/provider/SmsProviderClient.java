package com.example.smsgateway.provider;

import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;

public interface SmsProviderClient {
    SendResult send(SendSmsRequest request);
}
