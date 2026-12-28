package ru.hgd.sdlc.application.execution.support;

import org.junit.jupiter.api.Test;
import ru.hgd.sdlc.application.execution.result.VisualReviewContext;
import ru.hgd.sdlc.domain.shared.ConflictException;
import ru.hgd.sdlc.domain.shared.ValidationException;
import ru.hgd.sdlc.domain.shared.util.ChecksumUtil;

import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VisualHtmlAnchorTest {
    private static final String HTML = "<body><main><h1 data-design-id='name'>Hello <b>world</b></h1><p>Next</p></main></body>";

    @Test
    void acceptsOnlyBoundedReworkSuggestionsOnTheConfirmedSource() throws Exception {
        var anchor = context(HTML, null, "0.1", "Next", 0.2);
        var changes = java.util.List.of(
                new VisualReviewContext.Operation("replace_text", null, "Next", "Continue", null),
                new VisualReviewContext.Operation("set_style_token", "color", null, "--color-text", null),
                new VisualReviewContext.Operation("set_style_value", "padding", null, "16px", null));
        var batch = new VisualReviewContext.Operation("batch", null, null, null, null, changes, "en");
        var confirmed = VisualHtmlAnchor.confirm(bytes(HTML), proposal(anchor, batch));
        assertThat(confirmed.operation().instruction()).isEqualTo(
                "Change text from “Next” to “Continue”\nChange text color to var(--color-text)\nChange padding to 16px");
        var russian = new VisualReviewContext.Operation("batch", null, null, null, null, changes, "ru");
        assertThat(russian.instruction()).contains("Изменить текст", "var(--color-text)", "16px");
        var mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        assertThat(mapper.readValue(mapper.writeValueAsBytes(batch), VisualReviewContext.Operation.class)).isEqualTo(batch);
        var duplicate = new VisualReviewContext.Operation("batch", null, null, null, null,
                java.util.List.of(changes.getFirst(), changes.getFirst()), "ru");
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), proposal(anchor, duplicate)))
                .isInstanceOf(ValidationException.class);
        for (var change : changes) {
            assertThat(VisualHtmlAnchor.confirm(bytes(HTML), proposal(anchor, change)).operation()).isEqualTo(change);
            assertThat(change.instruction()).contains(change.newValue());
        }
        for (var invalid : java.util.List.of(
                new VisualReviewContext.Operation("replace_text", null, "Wrong", "Continue", null),
                new VisualReviewContext.Operation("set_style_token", "color", null, "url(x)", null),
                new VisualReviewContext.Operation("set_style_value", "color", null, "12px", null),
                new VisualReviewContext.Operation("set_style_value", "position", null, "12px", null),
                new VisualReviewContext.Operation("cancel", null, null, null, null))) {
            assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), proposal(anchor, invalid)))
                    .isInstanceOf(ValidationException.class);
        }
    }

    private VisualReviewContext proposal(VisualReviewContext anchor, VisualReviewContext.Operation operation) {
        return new VisualReviewContext(null, anchor.fileSha256(), anchor.elementId(), anchor.point(), anchor.viewport(),
                anchor.quote(), null, null, operation, anchor.elementPath());
    }

    @Test
    void confirmsStableIdsAndOriginalElementPaths() {
        var stable = context(HTML, "name", null, "Hello world", 0.2);
        assertThat(VisualHtmlAnchor.confirm(bytes(HTML), stable)).isEqualTo(stable);
        var path = context(HTML, null, "0.1", "Next", 1.0);
        assertThat(VisualHtmlAnchor.confirm(bytes(HTML), path)).isEqualTo(path);
    }

    @Test
    void confirmsOnlyTheCenterOfTheWholeSvgImage() {
        String svg = "<svg xmlns='http://www.w3.org/2000/svg'><circle id='shape' r='8'/></svg>";
        var image = context(svg, null, null, "", 0.5);
        assertThat(VisualHtmlAnchor.confirmSvg(bytes(svg), image)).isEqualTo(image);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirmSvg(bytes(svg), context(svg, "shape", null, "", 0.5)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirmSvg(bytes(svg), context(svg, null, null, "", 0.2)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirmSvg(bytes(svg + " "), image))
                .isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), context(HTML, null, null, "", 0.5)))
                .isInstanceOf(ValidationException.class);
    }

    @Test
    void normalizesUnicodeWhitespaceAndTrimsTheQuoteAtTheSameCutoffAsTheBrowser() {
        String html = "<body><p data-design-id='name'>\uFEFF\u00A0first\u0085second\uFEFF</p></body>";
        assertThat(VisualHtmlAnchor.confirm(bytes(html), context(html, "name", null, "first second", 0.5)).quote())
                .isEqualTo("first second");
        String longQuote = "x".repeat(511);
        String longHtml = "<p data-design-id='name'>" + longQuote + " more text</p>";
        assertThat(VisualHtmlAnchor.confirm(bytes(longHtml), context(longHtml, "name", null, longQuote, 0.5)).quote())
                .isEqualTo(longQuote);
    }

    @Test
    void rejectsStaleContentAndIncorrectExcerpt() {
        var selected = context(HTML, "name", null, "Hello world", 0.2);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML + " "), selected)).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), context(HTML, "name", null, "Wrong", 0.2)))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void rejectsAmbiguousIdsInvalidPathsAndOutsidePoints() {
        String duplicate = HTML.replace("<p>", "<p data-design-id='name'>");
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(duplicate), context(duplicate, "name", null, "Hello world", 0.2)))
                .isInstanceOf(ValidationException.class).hasMessageContaining("ambiguous");
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), context(HTML, null, "0.99", "Next", 0.2)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), context(HTML, null, "0.0", "Hello world", 0.2)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), context(HTML, "name", null, "Hello world", Double.NaN)))
                .isInstanceOf(ValidationException.class);
        assertThatThrownBy(() -> VisualHtmlAnchor.confirm(bytes(HTML), context(HTML, "name", null, "Hello world", 1.1)))
                .isInstanceOf(ValidationException.class);
    }

    private static byte[] bytes(String html) { return html.getBytes(StandardCharsets.UTF_8); }

    private static VisualReviewContext context(String html, String id, String path, String quote, double x) {
        return new VisualReviewContext(null, ChecksumUtil.sha256(bytes(html)), id, new VisualReviewContext.Point(x, 0.5),
                new VisualReviewContext.Viewport(1440, 900), quote, null, null, null, path);
    }
}
