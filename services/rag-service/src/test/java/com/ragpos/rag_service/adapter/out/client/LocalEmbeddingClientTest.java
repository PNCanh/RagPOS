package com.ragpos.rag_service.adapter.out.client;

import com.ragpos.rag_service.configuration.EmbeddingProperties;
import org.junit.jupiter.api.Test;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** Runs the real model when it was downloaded into models/ (see the README); skipped otherwise. */
class LocalEmbeddingClientTest {

    private static final String MODEL_DIR = new EmbeddingProperties().getModelDir();

    @Test
    void embedsVietnameseSoThatParaphrasesAreCloserThanUnrelatedText() throws Exception {
        assumeTrue(Files.isRegularFile(Path.of(MODEL_DIR, LocalEmbeddingClient.MODEL_FILE)), "embedding model not downloaded");
        LocalEmbeddingClient client = new LocalEmbeddingClient(new EmbeddingProperties());
        try {
            assertThat(client.enabled()).isTrue();
            List<float[]> v = client.embed(List.of(
                    "Hộ kinh doanh có doanh thu dưới 100 triệu đồng một năm thì không phải nộp thuế.",
                    "Mức doanh thu nào thì hộ kinh doanh được miễn thuế?",
                    "Cửa hàng mở cửa đến 23 giờ đêm giao thừa."));
            assertThat(v).allSatisfy(x -> assertThat(x).hasSize(LocalEmbeddingClient.DIMENSION));
            assertThat(dot(v.get(0), v.get(0))).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-3));
            assertThat(dot(v.get(0), v.get(1))).isGreaterThan(dot(v.get(1), v.get(2)) + 0.1);
            // Batched or alone, a text gets nearly the same vector (the int8 model quantises activations per batch).
            float[] alone = client.embed(List.of("Cửa hàng mở cửa đến 23 giờ đêm giao thừa.")).get(0);
            assertThat(dot(alone, v.get(2))).isGreaterThan(0.98);
        } finally {
            client.close();
        }
    }

    @Test
    void isDisabledWithoutTheModelFiles() {
        EmbeddingProperties properties = new EmbeddingProperties();
        properties.setModelDir("does-not-exist");
        assertThat(new LocalEmbeddingClient(properties).enabled()).isFalse();
    }

    private static double dot(float[] a, float[] b) {
        double sum = 0;
        for (int i = 0; i < a.length; i++) sum += a[i] * b[i];
        return sum;
    }
}
