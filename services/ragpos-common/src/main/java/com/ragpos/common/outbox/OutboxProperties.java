package com.ragpos.common.outbox;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ragpos.outbox")
public class OutboxProperties {

    /** Turns the outbox publisher and relay scheduler on (both need a JdbcTemplate and an outbox_events table). */
    private boolean enabled = false;
    /** Absolute URL that receives event envelopes, e.g. http://report-service:8085/internal/events. */
    private String targetUrl;
    /** Name of this service, sent as X-Source-Service and inside the envelope. */
    private String sourceService;
    /** Rows picked up per run. */
    private int batchSize = 50;
    /** Base delay (seconds) for exponential backoff after a failed delivery; capped at maxBackoffSeconds. */
    private int baseBackoffSeconds = 5;
    private int maxBackoffSeconds = 300;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getTargetUrl() {
        return targetUrl;
    }

    public void setTargetUrl(String targetUrl) {
        this.targetUrl = targetUrl;
    }

    public String getSourceService() {
        return sourceService;
    }

    public void setSourceService(String sourceService) {
        this.sourceService = sourceService;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public int getBaseBackoffSeconds() {
        return baseBackoffSeconds;
    }

    public void setBaseBackoffSeconds(int baseBackoffSeconds) {
        this.baseBackoffSeconds = baseBackoffSeconds;
    }

    public int getMaxBackoffSeconds() {
        return maxBackoffSeconds;
    }

    public void setMaxBackoffSeconds(int maxBackoffSeconds) {
        this.maxBackoffSeconds = maxBackoffSeconds;
    }
}
