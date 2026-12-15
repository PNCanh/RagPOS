package com.ragpos.rag_service.application.seed;

import com.ragpos.rag_service.application.seed.SeedFile.SeedNode;
import com.ragpos.rag_service.application.seed.SeedFile.SeedRelation;
import com.ragpos.rag_service.domain.model.LegalEnums.DocType;
import com.ragpos.rag_service.domain.model.LegalEnums.EffectiveStatus;
import com.ragpos.rag_service.domain.model.LegalEnums.Field;
import com.ragpos.rag_service.domain.model.LegalEnums.Level;
import com.ragpos.rag_service.domain.model.LegalEnums.RelationType;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Structural checks on a seed file before anything touches the database; returns human-readable problems. */
public final class SeedValidator {

    private SeedValidator() {
    }

    public static List<String> validate(String fileName, SeedFile file) {
        List<String> problems = new ArrayList<>();
        if (file == null || file.document() == null) {
            problems.add(fileName + ": missing document");
            return problems;
        }
        var doc = file.document();
        require(problems, fileName, "document.docNumber", doc.docNumber());
        require(problems, fileName, "document.title", doc.title());
        require(problems, fileName, "document.issuer", doc.issuer());
        if (doc.issuedDate() == null) problems.add(fileName + ": document.issuedDate is required");
        checkEnum(problems, fileName, "document.docType", doc.docType(), DocType.class);
        checkEnum(problems, fileName, "document.field", doc.field(), Field.class);
        checkEnum(problems, fileName, "document.effectiveStatus", doc.effectiveStatus(), EffectiveStatus.class);

        if (file.nodes() == null || file.nodes().isEmpty()) {
            problems.add(fileName + ": nodes must not be empty");
            return problems;
        }
        Set<String> keys = new HashSet<>();
        for (SeedNode node : file.nodes()) {
            String where = fileName + " node '" + node.key() + "'";
            if (node.key() == null || node.key().isBlank()) {
                problems.add(fileName + ": a node has no key");
                continue;
            }
            if (!keys.add(node.key())) problems.add(where + ": duplicate key");
            require(problems, where, "label", node.label());
            checkEnum(problems, where, "level", node.level(), Level.class);
            boolean chapter = "CHUONG".equals(node.level());
            if (!chapter && (node.content() == null || node.content().isBlank())) {
                problems.add(where + ": content is required for " + node.level());
            }
            if (chapter && node.content() != null) problems.add(where + ": CHUONG must not carry content");
        }
        for (SeedNode node : file.nodes()) {
            if (node.parent() != null && !keys.contains(node.parent())) {
                problems.add(fileName + " node '" + node.key() + "': parent '" + node.parent() + "' not found");
            }
            if (node.parent() != null && node.parent().equals(node.key())) {
                problems.add(fileName + " node '" + node.key() + "': is its own parent");
            }
        }
        if (file.relations() != null) {
            for (SeedRelation relation : file.relations()) {
                String where = fileName + " relation " + relation.fromKey() + " -> " + relation.toDocNumber() + "/" + relation.toKey();
                if (!keys.contains(relation.fromKey())) problems.add(where + ": fromKey not found");
                require(problems, where, "toDocNumber", relation.toDocNumber());
                require(problems, where, "toKey", relation.toKey());
                checkEnum(problems, where, "type", relation.type(), RelationType.class);
            }
        }
        return problems;
    }

    private static void require(List<String> problems, String where, String name, String value) {
        if (value == null || value.isBlank()) problems.add(where + ": " + name + " is required");
    }

    private static <E extends Enum<E>> void checkEnum(List<String> problems, String where, String name, String value, Class<E> type) {
        if (value == null) {
            problems.add(where + ": " + name + " is required");
            return;
        }
        try {
            Enum.valueOf(type, value);
        } catch (IllegalArgumentException e) {
            problems.add(where + ": " + name + " '" + value + "' is not one of " + List.of(type.getEnumConstants()));
        }
    }
}
