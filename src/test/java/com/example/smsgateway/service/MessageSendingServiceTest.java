package com.example.smsgateway.service;

import com.example.smsgateway.flag.MigrationFlagService;
import com.example.smsgateway.metrics.MessagingMetrics;
import com.example.smsgateway.provider.InfobipClient;
import com.example.smsgateway.provider.ProviderException;
import com.example.smsgateway.provider.TwilioClient;
import com.example.smsgateway.provider.dto.SendResult;
import com.example.smsgateway.provider.dto.SendSmsRequest;
import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerConfig;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class MessageSendingServiceTest {

    private MigrationFlagService flagService;
    private TwilioClient twilioClient;
    private InfobipClient infobipClient;
    private MessagingMetrics metrics;
    private SimpleMeterRegistry meterRegistry;
    private CircuitBreakerRegistry circuitBreakerRegistry;

    @BeforeEach
    void setUp() {
        flagService = mock(MigrationFlagService.class);
        twilioClient = mock(TwilioClient.class);
        infobipClient = mock(InfobipClient.class);
        meterRegistry = new SimpleMeterRegistry();
        metrics = new MessagingMetrics(meterRegistry);

        CircuitBreakerConfig config = CircuitBreakerConfig.custom()
                .slidingWindowSize(2)
                .minimumNumberOfCalls(2)
                .failureRateThreshold(50)
                .permittedNumberOfCallsInHalfOpenState(1)
                .waitDurationInOpenState(Duration.ofSeconds(60))
                .build();
        circuitBreakerRegistry = CircuitBreakerRegistry.of(config);
    }

    private MessageSendingService newService() {
        return new MessageSendingService(flagService, twilioClient, infobipClient, metrics, circuitBreakerRegistry);
    }

    @Test
    void twilioPrimaryPathNeverTouchesTheCircuitBreaker() {
        when(flagService.resolveProvider("+15550005678")).thenReturn(MigrationFlagService.Provider.TWILIO);
        when(twilioClient.send(any())).thenReturn(new SendResult("TWILIO", "SM123", "queued"));

        SendResult result = newService().send(new SendSmsRequest("+15550005678", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        verifyNoInteractions(infobipClient);
        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("infobipCircuitBreaker");
        assertThat(breaker.getMetrics().getNumberOfBufferedCalls()).isZero();
    }

    @Test
    void infobipPrimaryHappyPathNeverCallsTwilio() {
        when(flagService.resolveProvider("+19000000060")).thenReturn(MigrationFlagService.Provider.INFOBIP);
        when(infobipClient.send(any())).thenReturn(new SendResult("INFOBIP", "msg-1", "PENDING_ENROUTE"));

        SendResult result = newService().send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("INFOBIP");
        verifyNoInteractions(twilioClient);
    }

    @Test
    void infobipFailureFallsBackToTwilioAndIncrementsFallbackMetric() {
        when(flagService.resolveProvider("+19000000060")).thenReturn(MigrationFlagService.Provider.INFOBIP);
        when(infobipClient.send(any())).thenThrow(new ProviderException("boom", new RuntimeException()));
        when(twilioClient.send(any())).thenReturn(new SendResult("TWILIO", "SM999", "queued"));

        SendResult result = newService().send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        verify(twilioClient).send(any());
        assertThat(meterRegistry.counter("sms.fallback.count", "from", "INFOBIP", "to", "TWILIO").count())
                .isEqualTo(1.0);
    }

    @Test
    void circuitOpensAfterThresholdAndSubsequentCallsSkipInfobipEntirely() {
        when(flagService.resolveProvider("+19000000060")).thenReturn(MigrationFlagService.Provider.INFOBIP);
        when(infobipClient.send(any())).thenThrow(new ProviderException("boom", new RuntimeException()));
        when(twilioClient.send(any())).thenReturn(new SendResult("TWILIO", "SM999", "queued"));

        MessageSendingService service = newService();
        service.send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));
        service.send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        CircuitBreaker breaker = circuitBreakerRegistry.circuitBreaker("infobipCircuitBreaker");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.OPEN);

        clearInvocations(infobipClient);
        SendResult result = service.send(new SendSmsRequest("+19000000060", "+15005550006", "hi"));

        assertThat(result.provider()).isEqualTo("TWILIO");
        verifyNoInteractions(infobipClient);
    }
}
