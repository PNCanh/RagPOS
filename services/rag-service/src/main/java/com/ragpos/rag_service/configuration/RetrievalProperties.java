package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** Hybrid search over uploaded documents: candidates per retriever before rank fusion, and the vector cut-off. */
@ConfigurationProperties(prefix = "ragpos.retrieval")
public class RetrievalProperties {

    private int candidatesPerRetriever = 30;
    /** Vector neighbours below this cosine similarity are dropped (unrelated text would otherwise always fill the list). */
    private double minSimilarity = 0.35;

    public int getCandidatesPerRetriever() {
        return candidatesPerRetriever;
    }

    public void setCandidatesPerRetriever(int candidatesPerRetriever) {
        this.candidatesPerRetriever = candidatesPerRetriever;
    }

    public double getMinSimilarity() {
        return minSimilarity;
    }

    public void setMinSimilarity(double minSimilarity) {
        this.minSimilarity = minSimilarity;
    }
}
