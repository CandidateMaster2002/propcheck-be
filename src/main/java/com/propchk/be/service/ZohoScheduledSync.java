package com.propchk.be.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Periodically runs incremental Zoho CRM sync so the portal stays up-to-date
 * even when Zoho webhooks are not triggered or missed.
 */
@Component
public class ZohoScheduledSync {

    private static final Logger logger = LoggerFactory.getLogger(ZohoScheduledSync.class);

    private final ZohoLeadSyncService zohoLeadSyncService;
    private final AtomicBoolean running = new AtomicBoolean(false);

    @Value("${zoho.auto-sync.enabled:true}")
    private boolean autoSyncEnabled;

    @Value("${zoho.crm.refresh-token:}")
    private String refreshToken;

    public ZohoScheduledSync(ZohoLeadSyncService zohoLeadSyncService) {
        this.zohoLeadSyncService = zohoLeadSyncService;
    }

    /**
     * Runs every 5 minutes (300,000 ms after previous completion) to pull newly modified Lead Won records.
     */
    @Scheduled(fixedDelay = 300000, initialDelay = 90000)
    public void runIncrementalZohoSync() {
        if (!autoSyncEnabled || refreshToken == null || refreshToken.isBlank()) {
            return;
        }
        if (!running.compareAndSet(false, true)) {
            return;
        }
        try {
            int synced = zohoLeadSyncService.syncLeadWonRecords(false);
            if (synced > 0) {
                logger.info("Scheduled Zoho incremental sync complete — {} records synced", synced);
            }
        } catch (Exception e) {
            logger.warn("Scheduled Zoho incremental sync failed: {}", e.getMessage());
        } finally {
            running.set(false);
        }
    }
}
