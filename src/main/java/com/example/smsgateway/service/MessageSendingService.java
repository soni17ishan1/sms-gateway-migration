package com.example.smsgateway.service;

import com.example.smsgateway.flag.MigrationFlagService;
import com.example.smsgateway.metrics.MessagingMetrics;
import com.example.smsgateway.provider.InfobipClient;
import com.example.smsgateway.provider.TwilioClient;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

import java.util.function.Supplier;

@Service
public class MessageSendingService {

    private static final Logger log = LoggerFactory.getLogger(MessageSendingService.class);
    static final String CIRCUIT_BREAKER_NAME = "infobipCircuitBreaker";

    private final MigrationFlagService flagService;
    private final TwilioClient twilioClient;
    private final InfobipClient infobipClient;
    private final MessagingMetrics metrics;
    private final CircuitBreaker infobipCircuitBreaker;

    public MessageSendingService(MigrationFlagService flagService,
                                  TwilioClient twilioClient,
                                  InfobipClient infobipClient,
                                  MessagingMetrics metrics,
                                  CircuitBreakerRegistry circuitBreakerRegistry) {
        this.flagService = flagService;
        this.twilioClient = twilioClient;
        this.infobipClient = infobipClient;
        this.metrics = metrics;
        this.infobipCircuitBreaker = circuitBreakerRegistry.circuitBreaker(CIRCUIT_BREAKER_NAME);
    }

    public SendResult send(SendSmsRequest request) {
        MigrationFlagService.Provider provider = flagService.resolveProvider(request.to());
        if (provider == MigrationFlagService.Provider.INFOBIP) {
            return sendViaInfobipWithFallback(request);
        }
        return callTwilio(request);
    }

    private SendResult sendViaInfobipWithFallback(SendSmsRequest request) {
        Supplier<SendResult> decorated = CircuitBreaker.decorateSupplier(infobipCircuitBreaker, () -> callInfobip(request));
        try {
            return decorated.get();
        } catch (Exception e) {
            log.warn("event=fallback from=INFOBIP to=TWILIO reason={}", e.toString());
            metrics.recordFallback("INFOBIP", "TWILIO");
            return callTwilio(request);
        }
    }

    private SendResult callInfobip(SendSmsRequest request) {
        MDC.put("provider", "INFOBIP");
        log.info("event=provider-call-attempt provider=INFOBIP to={}", request.to());
        metrics.recordAttempt("INFOBIP");
        long start = System.nanoTime();
        try {
            SendResult result = infobipClient.send(request);
            metrics.recordSuccess("INFOBIP");
            log.info("event=provider-call-result provider=INFOBIP outcome=success status={}", result.status());
            return result;
        } catch (RuntimeException e) {
            metrics.recordFailure("INFOBIP");
            log.warn("event=provider-call-result provider=INFOBIP outcome=failure reason={}", e.toString());
            throw e;
        } finally {
            metrics.recordDuration("INFOBIP", System.nanoTime() - start);
            MDC.remove("provider");
        }
    }

    private SendResult callTwilio(SendSmsRequest request) {
        MDC.put("provider", "TWILIO");
        log.info("event=provider-call-attempt provider=TWILIO to={}", request.to());
        metrics.recordAttempt("TWILIO");
        long start = System.nanoTime();
        try {
            SendResult result = twilioClient.send(request);
            metrics.recordSuccess("TWILIO");
            log.info("event=provider-call-result provider=TWILIO outcome=success status={}", result.status());
            return result;
        } catch (RuntimeException e) {
            metrics.recordFailure("TWILIO");
            log.warn("event=provider-call-result provider=TWILIO outcome=failure reason={}", e.toString());
            throw e;
        } finally {
            metrics.recordDuration("TWILIO", System.nanoTime() - start);
            MDC.remove("provider");
        }
    }
}
