package dev.ahmershah.chunkkeel.web;

import dev.ahmershah.chunkkeel.engine.StorageEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public final class IntegrityMaintenance {
    private static final Logger LOG = LoggerFactory.getLogger(IntegrityMaintenance.class);
    private final StorageEngine engine;
    private final int batchSize;
    private final boolean enabled;

    public IntegrityMaintenance(StorageEngine engine, @Value("${chunkkeel.scrub-batch}") int batchSize, @Value("${chunkkeel.scrub-enabled}") boolean enabled) {
        if (batchSize < 1 || batchSize > 128) throw new IllegalArgumentException("Scrub batch size must be between 1 and 128");
        this.engine = engine;
        this.batchSize = batchSize;
        this.enabled = enabled;
    }

    @Scheduled(initialDelayString = "${chunkkeel.scrub-delay}", fixedDelayString = "${chunkkeel.scrub-delay}")
    public void run() {
        if (!enabled) return;
        try { engine.scrubNext(batchSize); }
        catch (RuntimeException ex) { LOG.warn("integrity_maintenance_failure type={}", ex.getClass().getSimpleName()); }
    }
}
