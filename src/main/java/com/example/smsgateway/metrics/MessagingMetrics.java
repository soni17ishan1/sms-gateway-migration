package com.example.smsgateway.metrics;

import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class MessagingMetrics {

    private final MeterRegistry registry;

    public MessagingMetrics(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordAttempt(String provider) {
        registry.counter("sms.send.attempts", "provider", provider).increment();
    }

    public void recordSuccess(String provider) {
        registry.counter("sms.send.success", "provider", provider).increment();
    }

    public void recordFailure(String provider) {
        registry.counter("sms.send.failure", "provider", provider).increment();
    }

    public void recordDuration(String provider, long nanos) {
        registry.timer("sms.send.duration", "provider", provider).record(Duration.ofNanos(nanos));
    }

    public void recordFallback(String from, String to) {
        registry.counter("sms.fallback.count", "from", from, "to", to).increment();
    }

    public void recordDeliveryStatus(String provider, String status) {
        registry.counter("sms.delivery.status", "provider", provider, "status", status).increment();
    }
}
