package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "ragpos.law")
public class LawProperties {

    private String seedLocation = "classpath:legal-seed/*.json";
    private boolean seedOnStartup = true;
    private int candidatesPerRetriever = 30;
    /** Cosine similarity below which a vector neighbour is ignored, so unrelated text never pads the result list. */
    private double minSimilarity = 0.3;

    public double getMinSimilarity() {
        return minSimilarity;
    }

    public void setMinSimilarity(double minSimilarity) {
        this.minSimilarity = minSimilarity;
    }

    public String getSeedLocation() {
        return seedLocation;
    }

    public void setSeedLocation(String seedLocation) {
        this.seedLocation = seedLocation;
    }

    public boolean isSeedOnStartup() {
        return seedOnStartup;
    }

    public void setSeedOnStartup(boolean seedOnStartup) {
        this.seedOnStartup = seedOnStartup;
    }

    public int getCandidatesPerRetriever() {
        return candidatesPerRetriever;
    }

    public void setCandidatesPerRetriever(int candidatesPerRetriever) {
        this.candidatesPerRetriever = candidatesPerRetriever;
    }
}
