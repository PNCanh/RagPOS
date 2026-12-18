package com.ragpos.rag_service;

import com.ragpos.rag_service.application.seed.SeedFile;
import com.ragpos.rag_service.application.seed.SeedValidator;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/** The shipped legal seed must parse, validate and have every cross-document relation resolvable. No database. */
class SeedFilesValidationTest {

    @Test
    void shippedSeedIsCoherent() throws Exception {
        ObjectMapper mapper = JsonMapper.builder().findAndAddModules().build();
        Resource[] resources = new PathMatchingResourcePatternResolver().getResources("classpath:legal-seed/*.json");
        assertThat(resources).as("legal-seed/*.json must ship with the service").isNotEmpty();

        List<String> problems = new ArrayList<>();
        Map<String, Set<String>> keysByDocument = new HashMap<>();
        List<SeedFile> files = new ArrayList<>();
        Set<String> numbers = new HashSet<>();
        for (Resource resource : resources) {
            SeedFile file = mapper.readValue(resource.getContentAsByteArray(), SeedFile.class);
            problems.addAll(SeedValidator.validate(resource.getFilename(), file));
            files.add(file);
            if (file.document() != null && file.nodes() != null) {
                if (!numbers.add(file.document().docNumber())) {
                    problems.add(resource.getFilename() + ": duplicate docNumber " + file.document().docNumber());
                }
                Set<String> keys = new HashSet<>();
                file.nodes().forEach(n -> keys.add(n.key()));
                keysByDocument.put(file.document().docNumber(), keys);
            }
        }
        for (SeedFile file : files) {
            if (file.relations() == null) continue;
            for (SeedFile.SeedRelation relation : file.relations()) {
                Set<String> targetKeys = keysByDocument.get(relation.toDocNumber());
                if (targetKeys == null || !targetKeys.contains(relation.toKey())) {
                    problems.add(file.document().docNumber() + " relation " + relation.fromKey() + " -> "
                            + relation.toDocNumber() + " " + relation.toKey() + ": target not in seed");
                }
            }
        }
        assertThat(problems).isEmpty();
    }
}
