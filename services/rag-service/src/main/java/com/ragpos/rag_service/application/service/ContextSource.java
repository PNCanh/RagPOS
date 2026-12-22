package com.ragpos.rag_service.application.service;

import java.util.Map;

/**
 * One passage offered to the chat model as a numbered source.
 *
 * @param kind     LAW (article/clause of the legal graph), DOCUMENT (passage of a file the owner uploaded) or DATA
 *                 (figures read from the sales services when the question was asked)
 * @param header   one line naming the source, shown to the model before the text
 * @param content  the text the model may answer from
 * @param citation what is stored with the answer when the model cites this source
 */
public record ContextSource(String kind, String header, String content, Map<String, Object> citation) {

    public static final String LAW = "LAW";
    public static final String DOCUMENT = "DOCUMENT";
    public static final String DATA = "DATA";
}
