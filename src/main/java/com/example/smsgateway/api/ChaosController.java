package com.example.smsgateway.api;

import com.example.smsgateway.stub.InfobipStubController;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
@RequestMapping("/api/v1/admin/chaos")
public class ChaosController {

    private final InfobipStubController infobipStubController;

    public ChaosController(InfobipStubController infobipStubController) {
        this.infobipStubController = infobipStubController;
    }

    @PostMapping("/infobip")
    public ResponseEntity<Map<String, Boolean>> setInfobipChaos(@RequestParam boolean enabled) {
        infobipStubController.setChaosEnabled(enabled);
        return ResponseEntity.ok(Map.of("infobipChaosEnabled", enabled));
    }
}
