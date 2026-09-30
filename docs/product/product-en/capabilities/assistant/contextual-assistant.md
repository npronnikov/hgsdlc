---
key: capabilities/assistant/contextual-assistant
title: Contextual chat and change proposals
group: AI assistant
order: 31
status: implemented
last_updated: 2026-09-25
id: AST-001
domain: assistant
---

# Contextual chat and change proposals

Open the assistant panel when you need help with the current screen. For example, you can discuss a Flow and receive a proposed change. You decide whether to apply it: accepted edits go into a draft that still needs to be reviewed and saved.

## Who can use it

The assistant is available to all signed-in users within their data access scope. Applying Flow changes is additionally restricted by catalog editor permissions.

## How it works

1. Open the floating assistant panel.
2. Start a new conversation or return to a conversation for the current screen.
3. Select an available model and ask a question. The assistant receives the page context with known secret fields masked.
4. Read the response. It appears progressively and is saved in history.
5. If a proposal to change the Flow appears, review its card and accept or reject the edits.
6. Check the accepted changes in the Flow editor. They are not saved yet: save the draft and publish the reviewed version separately.

## Conversation context

- Regular assistant conversations are grouped by the screen's `contextKey`.
- Users can switch between conversations for the current screen and all their conversations.
- Human Gate conversations appear in the same interface as a separate group; a closed Human Gate is read-only.

## Things to consider

- Known secret fields are masked. Arbitrary secrets in task text or source code may enter the context; consider the agent and model provider settings.
- If sending fails, first check the saved conversation history, then decide whether to resend the message.
- A timeout or interrupted response stream leaves previously saved history available.
- A proposal does not bypass permissions or the catalog lifecycle.

## Parameters and result

- Parameters: message, page context, selected conversation and model.
- Result: a saved response and, if present, a proposed Flow change.

## Where to find it

- In the interface: the floating assistant panel on authenticated pages.

## Further reading

- [Editing a Flow](../flow-design/flow-authoring.md)
- [Handling Human Gates](../human-gates/gate-processing.md)
- [Assistant description in version 2.1](../../../../releases/release-notes-2.1.0.md)
