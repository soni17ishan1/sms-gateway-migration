package com.example.smsgateway.flag;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MigrationFlagService {

    private static final Logger log = LoggerFactory.getLogger(MigrationFlagService.class);
    private static final String FLAG_KEY = "migration-to-infobip";

    private final int rolloutPercentage;

    public MigrationFlagService(@Value("${migration.infobip.rollout-percentage:20}") int rolloutPercentage) {
        this.rolloutPercentage = rolloutPercentage;
    }

    public enum Provider { TWILIO, INFOBIP }

    public Provider resolveProvider(String destinationNumber) {
        int bucket = bucketFor(destinationNumber);
        boolean useInfobip = bucket < rolloutPercentage;
        log.info("flagKey={} key={} bucket={} rolloutPercentage={} result={} reason=PERCENTAGE_ROLLOUT",
                FLAG_KEY, destinationNumber, bucket, rolloutPercentage, useInfobip);
        return useInfobip ? Provider.INFOBIP : Provider.TWILIO;
    }

    static int bucketFor(String destinationNumber) {
        return Math.floorMod(destinationNumber.hashCode(), 100);
    }
}
