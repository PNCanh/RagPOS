package com.ragpos.payment_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ragpos.payment")
public class PaymentProperties {

    private boolean mockEnabled = true;
    private String webhookSecret = "";
    private int qrExpiryMinutes = 10;

    public boolean isMockEnabled() {
        return mockEnabled;
    }

    public void setMockEnabled(boolean mockEnabled) {
        this.mockEnabled = mockEnabled;
    }

    public String getWebhookSecret() {
        return webhookSecret;
    }

    public void setWebhookSecret(String webhookSecret) {
        this.webhookSecret = webhookSecret;
    }

    public int getQrExpiryMinutes() {
        return qrExpiryMinutes;
    }

    public void setQrExpiryMinutes(int qrExpiryMinutes) {
        this.qrExpiryMinutes = qrExpiryMinutes;
    }
}
