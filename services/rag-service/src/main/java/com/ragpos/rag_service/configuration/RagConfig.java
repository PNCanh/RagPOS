package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
@EnableConfigurationProperties({RetrievalProperties.class, EmbeddingProperties.class, LlmProperties.class, ServiceUrlsProperties.class})
public class RagConfig {

    /** The household's clock: "hôm nay" in a question is a Vietnamese calendar day, as in the sales reports. */
    public static final ZoneId STORE_ZONE = ZoneId.of("Asia/Ho_Chi_Minh");

    @Bean
    Clock storeClock() {
        return Clock.system(STORE_ZONE);
    }
}
