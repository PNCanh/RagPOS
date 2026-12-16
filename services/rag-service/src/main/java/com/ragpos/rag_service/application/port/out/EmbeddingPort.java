package com.ragpos.rag_service.application.port.out;

import java.util.List;

/** Text embeddings from the configured model; {@link #enabled()} is false when no model is configured. */
public interface EmbeddingPort {

    boolean enabled();

    String modelName();

    /** One vector per input, in order; vectors have the configured dimension. */
    List<float[]> embed(List<String> texts);
}
