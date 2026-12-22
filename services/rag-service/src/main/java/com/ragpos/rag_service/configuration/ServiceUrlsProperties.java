package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Base URLs of the services the assistant reads the household's data from. */
@ConfigurationProperties(prefix = "ragpos.services")
public class ServiceUrlsProperties {

    private String reportUrl = "http://localhost:8085";
    private String orderUrl = "http://localhost:8083";
    private String inventoryUrl = "http://localhost:8082";
    private String productUrl = "http://localhost:8086";
    private String authUrl = "http://localhost:8081";

    public String getProductUrl() {
        return productUrl;
    }

    public void setProductUrl(String productUrl) {
        this.productUrl = productUrl;
    }

    public String getAuthUrl() {
        return authUrl;
    }

    public void setAuthUrl(String authUrl) {
        this.authUrl = authUrl;
    }

    public String getReportUrl() {
        return reportUrl;
    }

    public void setReportUrl(String reportUrl) {
        this.reportUrl = reportUrl;
    }

    public String getOrderUrl() {
        return orderUrl;
    }

    public void setOrderUrl(String orderUrl) {
        this.orderUrl = orderUrl;
    }

    public String getInventoryUrl() {
        return inventoryUrl;
    }

    public void setInventoryUrl(String inventoryUrl) {
        this.inventoryUrl = inventoryUrl;
    }
}
