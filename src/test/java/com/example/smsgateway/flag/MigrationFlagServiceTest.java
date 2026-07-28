package com.example.smsgateway.flag;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class MigrationFlagServiceTest {

    @Test
    void sameNumberAlwaysBucketsTheSameWay() {
        MigrationFlagService service = new MigrationFlagService(20);
        String number = "+15551234567";

        MigrationFlagService.Provider first = service.resolveProvider(number);
        MigrationFlagService.Provider second = service.resolveProvider(number);

        assertThat(first).isEqualTo(second);
    }

    @Test
    void distributionRoughlyMatchesConfiguredPercentage() {
        int rolloutPercentage = 20;
        MigrationFlagService service = new MigrationFlagService(rolloutPercentage);

        int sampleSize = 20_000;
        long infobipCount = 0;
        for (int i = 0; i < sampleSize; i++) {
            String number = "+1555" + String.format("%07d", i);
            if (service.resolveProvider(number) == MigrationFlagService.Provider.INFOBIP) {
                infobipCount++;
            }
        }

        double actualPercentage = (infobipCount * 100.0) / sampleSize;
        assertThat(actualPercentage).isBetween(rolloutPercentage - 2.0, rolloutPercentage + 2.0);
    }

    @Test
    void zeroPercentRolloutAlwaysSelectsTwilio() {
        MigrationFlagService service = new MigrationFlagService(0);
        assertThat(service.resolveProvider("+15551234567")).isEqualTo(MigrationFlagService.Provider.TWILIO);
    }

    @Test
    void hundredPercentRolloutAlwaysSelectsInfobip() {
        MigrationFlagService service = new MigrationFlagService(100);
        assertThat(service.resolveProvider("+15551234567")).isEqualTo(MigrationFlagService.Provider.INFOBIP);
    }
}
