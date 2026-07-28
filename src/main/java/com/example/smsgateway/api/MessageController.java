package com.example.smsgateway.api;

import com.example.smsgateway.api.dto.SendMessageRequest;
import com.example.smsgateway.api.dto.SendMessageResponse;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import com.example.smsgateway.service.MessageSendingService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/messages")
public class MessageController {

    private final MessageSendingService messageSendingService;

    public MessageController(MessageSendingService messageSendingService) {
        this.messageSendingService = messageSendingService;
    }

    @PostMapping
    public ResponseEntity<SendMessageResponse> send(@RequestBody SendMessageRequest request) {
        SendResult result = messageSendingService.send(
                new SendSmsRequest(request.to(), request.from(), request.body()));
        return ResponseEntity.ok(new SendMessageResponse(result.provider(), result.providerMessageId(), result.status()));
    }
}
