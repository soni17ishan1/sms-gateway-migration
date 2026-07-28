package com.example.smsgateway.stub;

import com.example.smsgateway.provider.dto.TwilioSendResponse;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/dummy/twilio")
public class TwilioStubController {

    @PostMapping(value = "/2010-04-01/Messages.json", consumes = "application/x-www-form-urlencoded")
    public ResponseEntity<TwilioSendResponse> send(@RequestParam("To") String to,
                                                     @RequestParam("From") String from,
                                                     @RequestParam("Body") String body) {
        String sid = "SM" + UUID.randomUUID().toString().replace("-", "");
        return ResponseEntity.ok(new TwilioSendResponse(sid, "queued"));
    }
}
