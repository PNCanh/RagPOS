package com.ragpos.rag_service.domain.model;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Accent folding and a small stop-word list, enough to turn a question into search terms and scope keywords. */
public final class VietnameseText {

    private static final Set<String> STOP_WORDS = Set.of(
            "la", "cua", "va", "co", "duoc", "cho", "khi", "nao", "gi", "bao", "nhieu", "thi", "phai", "khong", "nhu", "the",
            "nay", "do", "cac", "nhung", "mot", "ve", "voi", "trong", "theo", "tu", "den", "hay", "hoac", "toi", "minh", "em",
            "anh", "chi", "a", "oi", "hoi", "xin", "can", "muon", "biet", "lam", "sao", "ra", "len", "bi", "da", "se", "dang",
            "con", "ma", "neu", "de", "o", "tai", "roi", "nhe", "vay", "nua", "cung", "hon", "rat", "qua", "it",
            "ai", "dau", "day", "kia", "no", "ho", "chung", "ta");

    private VietnameseText() {
    }

    /** Lower case, accents removed, đ → d: "Lệ phí môn bài" → "le phi mon bai". */
    public static String fold(String text) {
        if (text == null) return "";
        String folded = Normalizer.normalize(text, Normalizer.Form.NFD).replaceAll("\\p{M}", "").toLowerCase(Locale.ROOT);
        return folded.replace('đ', 'd').replace('Đ', 'd');
    }

    /** Words of the question (original spelling) that are not stop words or punctuation, in order, without duplicates. */
    public static List<String> significantWords(String text) {
        List<String> words = new ArrayList<>();
        List<String> seen = new ArrayList<>();
        for (String word : text.trim().split("[^\\p{L}\\p{N}/]+")) {
            if (word.isBlank()) continue;
            String key = fold(word);
            if (key.length() < 2 || STOP_WORDS.contains(key) || seen.contains(key)) continue;
            seen.add(key);
            words.add(word);
        }
        return words;
    }
}
