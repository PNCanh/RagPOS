package com.ragpos.report_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ragpos.report")
public class ReportProperties {

    private long reconcileIntervalMs = 300_000;
    private long inboxRetryIntervalMs = 60_000;
    /** Used when Auth knows no time zone / currency for a tenant. */
    private String defaultTimeZone = "Asia/Ho_Chi_Minh";
    private String defaultCurrency = "VND";

    public long getReconcileIntervalMs() {
        return reconcileIntervalMs;
    }

    public void setReconcileIntervalMs(long reconcileIntervalMs) {
        this.reconcileIntervalMs = reconcileIntervalMs;
    }

    public long getInboxRetryIntervalMs() {
        return inboxRetryIntervalMs;
    }

    public void setInboxRetryIntervalMs(long inboxRetryIntervalMs) {
        this.inboxRetryIntervalMs = inboxRetryIntervalMs;
    }

    public String getDefaultTimeZone() {
        return defaultTimeZone;
    }

    public void setDefaultTimeZone(String defaultTimeZone) {
        this.defaultTimeZone = defaultTimeZone;
    }

    public String getDefaultCurrency() {
        return defaultCurrency;
    }

    public void setDefaultCurrency(String defaultCurrency) {
        this.defaultCurrency = defaultCurrency;
    }
}
