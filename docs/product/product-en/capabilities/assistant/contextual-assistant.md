---
key: capabilities/assistant/contextual-assistant
title: Contextual chat and change proposals
group: AI assistant
order: 31
status: implemented
last_updated: 2027-01-01
id: AST-001
domain: assistant
---

# Contextual chat and change proposals

Select **AI Assistant** to open your personal chat for the current page or object. The panel opens on the right, or over the page on a narrow screen. The heading identifies the page or object you are discussing.

## Who can use it

The assistant uses data you have permission to access. The panel is unavailable in auditor mode and on the AI clarification page.

## Continuing a conversation

Choose a model if several are available, type your question and select **Send**. Your first question starts an agent session. For follow-up questions, the platform restores the saved session and sends current page data. It does not append the transcript from chat history to each request.

- The console, audit and artifacts for one Run share a chat. Selecting a different step changes the data for your next question. Another Run has its own conversation.
- Opening a Human Gate card switches the panel to your private chat for that Gate. Other participants have their own chats. You can attach a diff excerpt to your question. The discussion stays separate from the step’s working session. Return to the graph to resume the Run chat. Once the Gate closes, you can read your history if you still have access.
- A new form has its own chat. When you save the form, the chat moves to the new object unless you already have a chat for that object.

If you see a **New session** marker, you can still read earlier messages. The agent picks up the conversation from the marker.

## What the agent receives

Select **Context** in the panel header.

- **Before your first question**, you can preview the request with your draft question and page data. The preview does not call the agent. The platform refreshes page data when you send the question, so the request may change.
- **After sending**, you can inspect saved request snapshots, timestamps, status and any replies. The latest request is expanded. Open an earlier one to check which instructions, data and file excerpts it contained at the time.

When available, the snapshot also shows the model, input and output token counts, tool calls and their status. **Materials available to the agent** lists the files the agent could open. A file can appear on that list even if the agent never read it.

The panel shows the exchange between the platform and the agent. The agent may compress its history. Its internal memory is not visible here. The platform masks known secret fields, but keys embedded in free text or code may still be visible. Check the material before sending.

## Closing or clearing the chat

**Close** hides the panel. Reopening it on the same page restores your draft and reading position. Signing out clears local drafts. Your saved conversation remains available when you sign back in, subject to your permissions and the retention period.

**Clear chat** asks for confirmation. If the agent is still responding, select **Stop reply** first. Clearing the chat makes the previous conversation and snapshots inaccessible and removes the draft and any attached diff. Your model selection stays in place. Your next question starts a new session.

## If something goes wrong

- If the agent could not restore the session, your question was not sent. Try again or clear the chat to start a new session.
- If the connection dropped or the agent’s state could not be saved, your question may have reached the agent. Check the chat history and **Context** before resending.

## Change proposals

If you see a Flow change proposal card, review it and accept or decline the edits. Applying changes requires catalog editor permissions. Review and save the draft in the Flow editor. Publish the reviewed version separately.

## Further reading

- [Editing a Flow](../flow-design/flow-authoring.md)
- [Handling Human Gates](../human-gates/gate-processing.md)
- [Assistant description in version 2.1](../../../../releases/release-notes-2.1.0.md)
