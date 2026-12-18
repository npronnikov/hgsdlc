package ru.hgd.sdlc.application.assistant.port.out;

public interface AssistantProposalText {
    // The stream-side holdback gates on the same marker as the parser.
    String PROPOSAL_FENCE_OPEN = "```assistant-proposal";

    String stripValidBlocks(String text);
}
