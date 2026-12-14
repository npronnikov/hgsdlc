package ru.hgd.sdlc.domain.assistant;

/** Kind of an assistant proposal; the wire/DB form is the snake_case wireName. */
public enum ProposalKind {

    FLOW_EDIT("flow_edit");

    private final String wireName;

    ProposalKind(String wireName) {
        this.wireName = wireName;
    }

    public String wireName() {
        return wireName;
    }

    public static ProposalKind fromWireName(String raw) {
        if (raw == null) {
            return null;
        }
        for (ProposalKind kind : values()) {
            if (kind.wireName.equals(raw.trim().toLowerCase(java.util.Locale.ROOT))) {
                return kind;
            }
        }
        return null;
    }
}
