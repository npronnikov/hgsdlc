package ru.hgd.sdlc.domain.shared.util;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Predicate;
import java.util.regex.Pattern;

public final class LogicalPathUtil {
    private LogicalPathUtil() {
    }

    public static boolean isAbsolutePathLike(String value) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String normalized = value.replace('\\', '/');
        return normalized.startsWith("/")
                || normalized.startsWith("//")
                || normalized.matches("^[A-Za-z]:/.*");
    }

    public static String normalizeRelative(String value) {
        String slashNormalized = value == null ? "" : value.replace('\\', '/');
        List<String> parts = new ArrayList<>();
        for (String part : slashNormalized.split("/")) {
            if (part.isBlank() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (parts.isEmpty()) {
                    return "../" + String.join("/", parts);
                }
                parts.removeLast();
                continue;
            }
            parts.add(part);
        }
        return String.join("/", parts);
    }

    public static boolean escapesRelativeRoot(String value) {
        String slashNormalized = value == null ? "" : value.replace('\\', '/');
        int depth = 0;
        for (String part : slashNormalized.split("/")) {
            if (part.isBlank() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                if (depth == 0) {
                    return true;
                }
                depth--;
                continue;
            }
            depth++;
        }
        return false;
    }

    public static String toSlashString(Path path) {
        return path == null ? "" : path.toString().replace('\\', '/');
    }

    public static boolean matchesGlob(String glob, String path) {
        return compileGlob(glob).test(path);
    }

    public static Predicate<String> compileGlob(String glob) {
        if (glob == null) {
            return ignored -> false;
        }
        Pattern pattern = Pattern.compile(globToRegex(normalizeGlob(glob)));
        return path -> path != null && pattern.matcher(normalizeRelative(path)).matches();
    }

    private static String normalizeGlob(String glob) {
        if (glob.indexOf('\\') < 0) {
            return normalizeRelative(glob);
        }
        String normalized = glob;
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    private static String globToRegex(String glob) {
        StringBuilder regex = new StringBuilder("^");
        for (int i = 0; i < glob.length(); i++) {
            char ch = glob.charAt(i);
            if (ch == '\\') {
                if (i + 1 < glob.length()) {
                    char escaped = glob.charAt(++i);
                    if ("\\.[]{}()+-*?^$|".indexOf(escaped) >= 0) {
                        regex.append('\\');
                    }
                    regex.append(escaped);
                } else {
                    regex.append("\\\\");
                }
                continue;
            }
            if (ch == '*') {
                boolean doublestar = i + 1 < glob.length() && glob.charAt(i + 1) == '*';
                if (doublestar) {
                    i++;
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
                        regex.append("(?:.*/)?");
                        i++;
                    } else {
                        regex.append(".*");
                    }
                } else {
                    regex.append("[^/]*");
                }
                continue;
            }
            if (ch == '?') {
                regex.append("[^/]");
                continue;
            }
            if (ch == '{') {
                int closingBrace = glob.indexOf('}', i + 1);
                if (closingBrace > i + 1) {
                    String[] alternatives = glob.substring(i + 1, closingBrace).split(",", -1);
                    if (alternatives.length > 1) {
                        regex.append("(?:");
                        for (int alternativeIndex = 0; alternativeIndex < alternatives.length; alternativeIndex++) {
                            if (alternativeIndex > 0) {
                                regex.append('|');
                            }
                            String alternativeRegex = globToRegex(alternatives[alternativeIndex]);
                            regex.append(alternativeRegex, 1, alternativeRegex.length() - 1);
                        }
                        regex.append(')');
                        i = closingBrace;
                        continue;
                    }
                }
            }
            if (ch == '[') {
                int closingBracket = glob.indexOf(']', i + 1);
                if (closingBracket > i + 1) {
                    String characterClass = glob.substring(i + 1, closingBracket);
                    boolean negated = characterClass.startsWith("!");
                    String content = negated ? characterClass.substring(1) : characterClass;
                    if (!content.isEmpty()) {
                        if (negated) {
                            regex.append("(?!/)[^");
                        } else {
                            regex.append('[');
                        }
                        appendRegexCharacterClassContent(regex, content);
                        regex.append(negated ? "]" : "&&[^/]]");
                        i = closingBracket;
                        continue;
                    }
                }
            }
            if ("\\.[]{}()+-^$|".indexOf(ch) >= 0) {
                regex.append('\\');
            }
            regex.append(ch);
        }
        regex.append('$');
        return regex.toString();
    }

    private static void appendRegexCharacterClassContent(StringBuilder regex, String content) {
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch == '\\' || ch == ']' || (ch == '^' && i == 0)) {
                regex.append('\\');
            }
            regex.append(ch);
        }
    }
}
