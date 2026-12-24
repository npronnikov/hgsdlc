package ru.hgd.sdlc.application.execution.result;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.PropertyNamingStrategies;
import com.fasterxml.jackson.databind.annotation.JsonNaming;

import java.util.List;
import java.util.UUID;

/** A point on an identified element of a specific HTML source. A proposed change is review feedback scoped to this source. */
@JsonInclude(JsonInclude.Include.NON_NULL)
@JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
@JsonIgnoreProperties(ignoreUnknown = true)
public record VisualReviewContext(
        UUID artifactVersionId,
        String fileSha256,
        String elementId,
        Point point,
        Viewport viewport,
        String quote,
        UUID activeEditId,
        String shownQuote,
        Operation operation,
        String elementPath
) {
    public record Point(Double x, Double y) {}
    public record Viewport(Integer width, Integer height) {}

    @JsonNaming(PropertyNamingStrategies.SnakeCaseStrategy.class)
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Operation(String type, String property,
                            @JsonProperty("old") @JsonInclude(JsonInclude.Include.ALWAYS) String oldValue,
                            @JsonProperty("new") String newValue, UUID supersedesId,
                            List<Operation> changes, String language) {
        public Operation(String type, String property, String oldValue, String newValue, UUID supersedesId) {
            this(type, property, oldValue, newValue, supersedesId, null, null);
        }

        public String instruction() {
            boolean english = "en".equals(language);
            if ("batch".equals(type)) {
                return String.join("\n", changes.stream().map(change -> change.describe(english)).toList());
            }
            return describe(english);
        }

        private String describe(boolean english) {
            if ("replace_text".equals(type)) {
                return english ? "Change text from “" + oldValue + "” to “" + newValue + "”"
                        : "Изменить текст с «" + oldValue + "» на «" + newValue + "»";
            }
            String value = "set_style_token".equals(type) ? "var(" + newValue + ")" : newValue;
            if (english) {
                String label = switch (property) {
                    case "color" -> "text color";
                    case "background-color" -> "background color";
                    default -> property;
                };
                return "Change " + label + " to " + value;
            }
            String label = switch (property) {
                case "color" -> "цвет текста";
                case "background-color" -> "цвет фона";
                case "padding" -> "внутренний отступ";
                case "margin" -> "внешний отступ";
                case "gap" -> "расстояние между элементами";
                default -> throw new IllegalArgumentException("Unsupported visual property");
            };
            return "Изменить " + label + " (" + property + ") на " + value;
        }
    }

    public VisualReviewContext withSource(String checksum, String verifiedQuote) {
        return new VisualReviewContext(artifactVersionId, checksum, elementId, point, viewport, verifiedQuote,
                activeEditId, shownQuote, operation, elementPath);
    }
}
