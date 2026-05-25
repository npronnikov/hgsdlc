package ru.hgd.sdlc.domain.execution;

public enum RunGateMode {
    SKIP_ALL_GATES,
    REQUIRE_ALL_GATES,
    REQUIRE_PO_GATES_ONLY;

    public static RunGateMode fromApiValue(String value) {
        return switch (value) {
            case "skip_all_gates" -> SKIP_ALL_GATES;
            case "require_all_gates" -> REQUIRE_ALL_GATES;
            case "require_po_gates_only" -> REQUIRE_PO_GATES_ONLY;
            default -> throw new IllegalArgumentException("Unsupported gate_mode: " + value);
        };
    }
}
