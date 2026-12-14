package ru.hgd.sdlc.application.benchmark;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import ru.hgd.sdlc.domain.shared.ValidationException;

import java.io.IOException;
import java.net.URI;
import java.util.List;
import java.util.Set;

/** Judge schemas are documents, never instructions to fetch network or filesystem resources. */
final class BenchmarkJudgeSchema {
    private static final String META_URI = "https://json-schema.org/draft/2020-12/";
    private static final Set<String> META_RESOURCES = Set.of("schema", "meta/core", "meta/applicator",
            "meta/unevaluated", "meta/validation", "meta/meta-data", "meta/format-annotation", "meta/content");
    private static final Set<String> MAP_SCHEMAS = Set.of("properties", "patternProperties", "$defs", "definitions",
            "dependentSchemas");
    private static final Set<String> SINGLE_SCHEMAS = Set.of("items", "additionalProperties", "unevaluatedProperties",
            "unevaluatedItems", "contains", "propertyNames", "not", "if", "then", "else", "contentSchema",
            "additionalItems");
    private static final Set<String> ARRAY_SCHEMAS = Set.of("allOf", "anyOf", "oneOf", "prefixItems");
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final JsonSchemaFactory LOCAL = factory(false);
    private static final JsonSchema META = factory(true).getSchema(URI.create(META_URI + "schema"));

    private BenchmarkJudgeSchema() { }

    static JsonSchema compile(String text) {
        try {
            JsonNode document = JSON.readTree(text);
            checkReferences(document, "#");
            JsonSchema schema = LOCAL.getSchema(document);
            schema.initializeValidators(); // getSchema alone leaves nested $ref/pattern validators uncompiled.
            return schema;
        } catch (ValidationException ex) {
            throw ex;
        } catch (IOException | RuntimeException ex) {
            throw new ValidationException("Invalid Final Judge schema: " + ex.getMessage());
        }
    }

    static void requireValidSchema(String schema) {
        compile(schema);
    }

    static List<String> validateResult(String schema, JsonNode result) {
        return compile(schema).validate(result).stream().map(error -> error.getMessage()).toList();
    }

    private static JsonSchemaFactory factory(boolean meta) {
        return JsonSchemaFactory.builder(JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V202012))
                .uriFetcher(uri -> {
                    // Only the trusted validator's bundled meta-schema may resolve external-looking URIs.
                    String value = uri.toString();
                    if (meta && value.startsWith(META_URI)) {
                        String resource = value.substring(META_URI.length());
                        if (META_RESOURCES.contains(resource)) {
                            var stream = BenchmarkJudgeSchema.class.getResourceAsStream("/draft/2020-12/" + resource);
                            if (stream != null) return stream;
                        }
                    }
                    throw new IOException("External schema resources are disabled: " + uri);
                }, "http", "https", "file", "jar", "ftp", "classpath", "resource")
                .build();
    }

    private static void checkReferences(JsonNode schema, String path) {
        if (schema != null && schema.isBoolean()) return;
        if (schema == null || !schema.isObject()) throw new ValidationException("Expected a schema at " + path);
        // Validate each subschema explicitly: this library version does not follow every meta-schema dynamic reference.
        var errors = META.validate(schema);
        if (!errors.isEmpty()) throw new ValidationException("Invalid Final Judge schema at " + path + ": "
                + errors.iterator().next().getMessage());
        if (schema.has("$id") || schema.has("id")) {
            throw new ValidationException("Final Judge schema cannot change its base URI at " + path);
        }
        if (schema.has("$schema") && !schema.path("$schema").asText().equals(META_URI + "schema")) {
            throw new ValidationException("Final Judge schema must use draft 2020-12 at " + path);
        }
        for (String keyword : Set.of("$ref", "$dynamicRef", "$recursiveRef")) {
            if (schema.has(keyword) && (!schema.get(keyword).isTextual() || !schema.get(keyword).asText().startsWith("#"))) {
                throw new ValidationException("Only in-document schema references are allowed at " + path + "/" + keyword);
            }
        }
        schema.fields().forEachRemaining(field -> {
            String key = field.getKey();
            JsonNode value = field.getValue();
            String child = path + "/" + key;
            if (MAP_SCHEMAS.contains(key) || key.equals("dependencies")) {
                value.fields().forEachRemaining(entry -> {
                    if (!key.equals("dependencies") || !entry.getValue().isArray()) {
                        checkReferences(entry.getValue(), child + "/" + entry.getKey());
                    }
                });
            } else if (SINGLE_SCHEMAS.contains(key) && !value.isArray()) {
                checkReferences(value, child);
            } else if (ARRAY_SCHEMAS.contains(key) || key.equals("items") && value.isArray()) {
                for (int i = 0; i < value.size(); i++) checkReferences(value.get(i), child + "/" + i);
            }
        });
    }
}
