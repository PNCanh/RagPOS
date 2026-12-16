package com.ragpos.rag_service.configuration;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties({LawProperties.class, LlmProperties.class})
public class LawConfig {
}
