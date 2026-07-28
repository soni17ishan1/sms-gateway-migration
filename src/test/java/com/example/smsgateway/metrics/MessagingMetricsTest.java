package com.example.smsgateway.metrics;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class MessagingMetricsTest {

    @Test
    void recordsAttemptsSuccessesFailuresDurationFallbacksAndDeliveryStatus() {
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        MessagingMetrics metrics = new MessagingMetrics(registry);

        metrics.recordAttempt("TWILIO");
        metrics.recordSuccess("TWILIO");
        metrics.recordFailure("INFOBIP");
        metrics.recordDuration("TWILIO", Duration.ofMillis(50).toNanos());
        metrics.recordFallback("INFOBIP", "TWILIO");
        metrics.recordDeliveryStatus("TWILIO", "delivered");

        assertThat(registry.counter("sms.send.attempts", "provider", "TWILIO").count()).isEqualTo(1.0);
        assertThat(registry.counter("sms.send.success", "provider", "TWILIO").count()).isEqualTo(1.0);
        assertThat(registry.counter("sms.send.failure", "provider", "INFOBIP").count()).isEqualTo(1.0);
        assertThat(registry.timer("sms.send.duration", "provider", "TWILIO").count()).isEqualTo(1);
        assertThat(registry.counter("sms.fallback.count", "from", "INFOBIP", "to", "TWILIO").count()).isEqualTo(1.0);
        assertThat(registry.counter("sms.delivery.status", "provider", "TWILIO", "status", "delivered").count())
                .isEqualTo(1.0);
    }
}
