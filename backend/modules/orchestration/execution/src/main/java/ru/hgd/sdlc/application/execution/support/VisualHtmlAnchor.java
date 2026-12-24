package ru.hgd.sdlc.application.execution.support;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Set;

/** Verifies an anchor against the original HTML without interpreting scripts, styles or remote resources. */
public final class VisualHtmlAnchor {
    public static final int MAX_BYTES = 512_000;
    private static final int MAX_QUOTE_LENGTH = 512;
    private static final int MAX_VIEWPORT_DIMENSION = 8192;

    private VisualHtmlAnchor() {}

    public static VisualReviewContext confirm(byte[] bytes, VisualReviewContext requested) {
        String html = validatedSource(bytes, requested);
        if ((requested.elementId() == null) == (requested.elementPath() == null)) {
            throw new ValidationException("Exactly one visual element anchor is required");
        }
        var document = Jsoup.parse(html);
        Element selected;
        if (requested.elementId() != null) {
            String id = requested.elementId();
            if (!id.matches("[A-Za-z0-9_.:-]{1,128}")) throw new ValidationException("Invalid data-design-id");
            var matches = document.getElementsByAttributeValue("data-design-id", id);
            // Jsoup matches attribute values case-insensitively. The stable marker is case-sensitive.
            var exact = matches.stream().filter(element -> id.equals(element.attr("data-design-id"))).toList();
            if (exact.size() != 1) throw new ValidationException("The visual element ID is absent or ambiguous");
            selected = exact.getFirst();
        } else {
            String path = requested.elementPath();
            if (!path.matches("(?:0|[1-9][0-9]{0,5})(?:\\.(?:0|[1-9][0-9]{0,5})){0,31}")) {
                throw new ValidationException("Invalid visual element path");
            }
            selected = document.body();
            for (String segment : path.split("\\.")) {
                int index = Integer.parseInt(segment);
                if (index >= selected.childrenSize()) throw new ValidationException("The visual element path is unavailable");
                selected = selected.child(index);
            }
            String id = selected.attr("data-design-id");
            if (!id.isEmpty()) throw new ValidationException("The element has a data-design-id; use its unambiguous ID");
        }
        if (selected == document.body() || selected.parents().stream().noneMatch(parent -> parent == document.body())) {
            throw new ValidationException("Visual comment target must be an element of the page body");
        }
        String quote = excerpt(selected);
        if (!quote.equals(requested.quote())) throw new ConflictException("Visual quote does not match the confirmed element");
        if (requested.operation() != null) validateChange(requested.operation(), selected, quote);
        return requested.withSource(requested.fileSha256(), quote);
    }

    private static void validateChange(VisualReviewContext.Operation change, Element element, String quote) {
        if (change.language() != null && !Set.of("en", "ru").contains(change.language())) {
            throw new ValidationException("Unsupported review language");
        }
        if ("batch".equals(change.type())) {
            var changes = change.changes();
            if (changes == null || changes.size() < 2 || changes.size() > 6 || change.property() != null
                    || change.oldValue() != null || change.newValue() != null || change.supersedesId() != null) {
                throw new ValidationException("Invalid group of visual changes");
            }
            var fields = new java.util.HashSet<String>();
            for (var item : changes) {
                if (item == null || "batch".equals(item.type()) || item.language() != null || !fields.add(item.property())) {
                    throw new ValidationException("Specify each visual property once");
                }
                validateChange(item, element, quote);
            }
            return;
        }
        if (change.changes() != null) throw new ValidationException("Unexpected nested visual changes");
        String value = change.newValue();
        if (change.supersedesId() != null || value == null || value.isBlank() || value.length() > MAX_QUOTE_LENGTH
                || value.chars().anyMatch(Character::isISOControl)) {
            throw new ValidationException("Invalid visual change request");
        }
        if ("replace_text".equals(change.type())) {
            if (quote.isBlank() || change.property() != null || element.childrenSize() != 0 || !quote.equals(change.oldValue())
                    || quote.equals(value) || element.wholeText().length() > MAX_QUOTE_LENGTH
                    || Set.of("script", "style", "template", "noscript").contains(element.normalName())) {
                throw new ValidationException("Select a simple text element and provide a different value");
            }
            return;
        }
        if (change.oldValue() != null || change.property() == null) {
            throw new ValidationException("Invalid style request");
        }
        boolean color = switch (change.property()) {
            case "color", "background-color" -> true;
            case "padding", "margin", "gap" -> false;
            default -> throw new ValidationException("Unsupported visual property");
        };
        boolean valid = switch (String.valueOf(change.type())) {
            case "set_style_token" -> value.matches("--[A-Za-z_][A-Za-z0-9_-]{0,125}");
            case "set_style_value" -> color ? value.matches("#[0-9a-fA-F]{6}") : value.matches("(0|[1-9][0-9]{0,2})px");
            default -> false;
        };
        if (!valid) throw new ValidationException("Invalid visual style value");
    }

    /** A standalone SVG has a single visual target: the center of the whole image. */
    public static VisualReviewContext confirmSvg(byte[] bytes, VisualReviewContext requested) {
        String svg = validatedSource(bytes, requested);
        if (requested.operation() != null || requested.elementId() != null || requested.elementPath() != null
                || requested.point().x() != 0.5 || requested.point().y() != 0.5 || !requested.quote().isEmpty()) {
            throw new ValidationException("SVG comments must target the center of the whole image");
        }
        var document = Jsoup.parse(svg, "", Parser.xmlParser());
        if (document.childrenSize() != 1 || !"svg".equals(document.child(0).tagName())) {
            throw new ValidationException("A standalone SVG image is required");
        }
        return requested.withSource(requested.fileSha256(), "");
    }

    private static String validatedSource(byte[] bytes, VisualReviewContext requested) {
        if (requested == null || requested.fileSha256() == null || !requested.fileSha256().matches("[0-9a-f]{64}")) {
            throw new ValidationException("A valid visual source SHA-256 is required");
        }
        if (requested.activeEditId() != null || requested.shownQuote() != null
                || requested.artifactVersionId() != null) {
            throw new ValidationException("Historical visual proposal fields are read-only");
        }
        if (requested.point() == null || !relative(requested.point().x()) || !relative(requested.point().y())) {
            throw new ValidationException("Visual comment point must lie inside the selected element");
        }
        if (requested.viewport() == null || !dimension(requested.viewport().width()) || !dimension(requested.viewport().height())) {
            throw new ValidationException("A bounded visual viewport is required");
        }
        if (requested.quote() == null || requested.quote().length() > MAX_QUOTE_LENGTH) {
            throw new ValidationException("A bounded visual quote is required");
        }
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_BYTES) {
            throw new ValidationException("Visual source exceeds the preview limit or is unavailable");
        }
        String checksum = ChecksumUtil.sha256(bytes);
        if (!checksum.equals(requested.fileSha256())) throw new ConflictException("The selected visual source has changed");
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException ex) {
            throw new ValidationException("Visual source must be UTF-8");
        }
    }

    /** DOM textContent semantics, including adjacent inline nodes without adding artificial spaces. */
    private static String excerpt(Element element) {
        var text = new StringBuilder();
        Deque<Node> remaining = new ArrayDeque<>();
        remaining.push(element);
        while (!remaining.isEmpty()) {
            Node node = remaining.pop();
            if (node instanceof TextNode part) text.append(part.getWholeText());
            if (node instanceof org.jsoup.nodes.DataNode data) text.append(data.getWholeData());
            for (int i = node.childNodeSize() - 1; i >= 0; i--) remaining.push(node.childNode(i));
        }
        String collapsed = text.toString().replaceAll("(?U)\\s+", " ").replaceAll("^[ \\uFEFF]+|[ \\uFEFF]+$", "");
        return collapsed.length() > MAX_QUOTE_LENGTH ? collapsed.substring(0, MAX_QUOTE_LENGTH).replaceAll("[ \\uFEFF]+$", "") : collapsed;
    }

    private static boolean relative(Double value) { return value != null && Double.isFinite(value) && value >= 0 && value <= 1; }
    private static boolean dimension(Integer value) { return value != null && value > 0 && value <= MAX_VIEWPORT_DIMENSION; }
}
