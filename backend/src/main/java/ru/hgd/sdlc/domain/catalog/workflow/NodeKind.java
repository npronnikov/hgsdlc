package ru.hgd.sdlc.domain.catalog.workflow;

public final class NodeKind {
    public static final String AI = "ai";
    public static final String COMMAND = "command";
    public static final String HUMAN_INPUT = "human_input";
    public static final String HUMAN_APPROVAL = "human_approval";
    public static final String TERMINAL = "terminal";
    public static final String EXTERNAL_COMMAND = "external_command";
    public static final String EXTERNAL_GATE = "external_gate";

    private NodeKind() {}
}
