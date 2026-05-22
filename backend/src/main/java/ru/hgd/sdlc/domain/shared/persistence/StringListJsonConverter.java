package ru.hgd.sdlc.domain.shared.persistence;

import jakarta.persistence.AttributeConverter;
import jakarta.persistence.Converter;

import java.util.ArrayList;
import java.util.List;

@Converter
public class StringListJsonConverter implements AttributeConverter<List<String>, String> {
    @Override
    public String convertToDatabaseColumn(List<String> attribute) {
        if (attribute == null) {
            return "[]";
        }
        StringBuilder builder = new StringBuilder("[");
        for (int i = 0; i < attribute.size(); i++) {
            if (i > 0) {
                builder.append(',');
            }
            String value = attribute.get(i);
            if (value == null) {
                builder.append("null");
            } else {
                builder.append('"').append(escape(value)).append('"');
            }
        }
        builder.append(']');
        return builder.toString();
    }

    @Override
    public List<String> convertToEntityAttribute(String dbData) {
        if (dbData == null || dbData.isBlank()) {
            return new ArrayList<>();
        }
        String trimmed = dbData.trim();
        if ("[]".equals(trimmed)) {
            return new ArrayList<>();
        }
        if (trimmed.length() < 2 || trimmed.charAt(0) != '[' || trimmed.charAt(trimmed.length() - 1) != ']') {
            throw new IllegalStateException("Failed to deserialize string list");
        }

        List<String> result = new ArrayList<>();
        int i = 1;
        while (i < trimmed.length() - 1) {
            while (i < trimmed.length() - 1 && Character.isWhitespace(trimmed.charAt(i))) {
                i++;
            }
            if (i >= trimmed.length() - 1) {
                break;
            }
            if (trimmed.startsWith("null", i)) {
                result.add(null);
                i += 4;
                while (i < trimmed.length() - 1 && Character.isWhitespace(trimmed.charAt(i))) {
                    i++;
                }
                if (i < trimmed.length() - 1) {
                    if (trimmed.charAt(i) != ',') {
                        throw new IllegalStateException("Failed to deserialize string list");
                    }
                    i++;
                }
                continue;
            }
            if (trimmed.charAt(i) != '"') {
                throw new IllegalStateException("Failed to deserialize string list");
            }
            i++;
            StringBuilder value = new StringBuilder();
            boolean escaped = false;
            boolean closed = false;
            while (i < trimmed.length() - 1) {
                char ch = trimmed.charAt(i++);
                if (escaped) {
                    value.append(unescape(ch));
                    escaped = false;
                    continue;
                }
                if (ch == '\\') {
                    escaped = true;
                    continue;
                }
                if (ch == '"') {
                    closed = true;
                    break;
                }
                value.append(ch);
            }
            if (escaped || !closed) {
                throw new IllegalStateException("Failed to deserialize string list");
            }
            result.add(value.toString());

            while (i < trimmed.length() - 1 && Character.isWhitespace(trimmed.charAt(i))) {
                i++;
            }
            if (i < trimmed.length() - 1) {
                if (trimmed.charAt(i) != ',') {
                    throw new IllegalStateException("Failed to deserialize string list");
                }
                i++;
            }
        }

        return result;
    }

    private static String escape(String value) {
        StringBuilder builder = new StringBuilder(value.length());
        for (int i = 0; i < value.length(); i++) {
            char ch = value.charAt(i);
            if (ch == '"' || ch == '\\') {
                builder.append('\\');
            }
            builder.append(ch);
        }
        return builder.toString();
    }

    private static char unescape(char escaped) {
        return switch (escaped) {
            case '"' -> '"';
            case '\\' -> '\\';
            case '/' -> '/';
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            default -> escaped;
        };
    }
}
