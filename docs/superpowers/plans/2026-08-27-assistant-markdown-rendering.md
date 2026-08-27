# Assistant Chat Markdown Rendering Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Render assistant chat replies as readable, safe GitHub-Flavored Markdown while preserving user messages as literal text.

**Architecture:** Reuse the existing shared `MarkdownPreview` component, which already wraps `react-markdown`, enables `remark-gfm`, opens links safely, and renders fenced code blocks. Keep role selection inside the assistant bubble: user content follows the current plain-text path, while assistant content is passed to `MarkdownPreview`; add chat-scoped CSS so Markdown fits compact bubbles without changing previews elsewhere.

**Tech Stack:** React 18, TypeScript, `react-markdown` 9, `remark-gfm` 4, Ant Design theme tokens, Vitest, Testing Library.

---

## File map

- Create `frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx`: focused rendering tests for user text, assistant Markdown, safe HTML handling, and streamed updates.
- Modify `frontend/src/domains/assistant/ui/AssistantMessageList.tsx`: choose plain text or `MarkdownPreview` based on the message role.
- Modify `frontend/src/styles/styles.css`: compact, chat-scoped typography and overflow rules for Markdown elements.

No dependency or backend changes are required: `react-markdown` and `remark-gfm` are already present in `frontend/package.json`, and stored/streamed message payloads remain unchanged.

### Task 1: Characterize the chat rendering contract

**Files:**
- Create: `frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx`

- [ ] **Step 1: Add the focused rendering tests**

Create the test file with direct coverage of the public `AssistantMessageList` component:

```tsx
import { render, screen, within } from '@testing-library/react';
import { describe, expect, it } from 'vitest';
import { TESTIDS } from '@shared/index';
import type { ChatMessage } from '../model';
import { AssistantMessageList } from './AssistantMessageList';

if (!window.HTMLElement.prototype.scrollIntoView) {
  window.HTMLElement.prototype.scrollIntoView = (): void => {};
}

const message = (
  id: string,
  role: ChatMessage['role'],
  text: string,
): ChatMessage => ({ id, role, text });

function renderList(messages: ChatMessage[]) {
  return render(
    <AssistantMessageList
      messages={messages}
      isTyping={false}
      error={null}
      activeThreadKey="chat:c1"
    />,
  );
}

describe('AssistantMessageList Markdown rendering', () => {
  it('keeps Markdown syntax literal in user messages', () => {
    renderList([message('u1', 'user', '**literal**\n# not a heading')]);

    const bubble = screen.getByTestId(TESTIDS.assistant.bubble('user'));
    expect(bubble).toHaveTextContent('**literal** # not a heading');
    expect(within(bubble).queryByRole('heading')).toBeNull();
    expect(bubble.querySelector('strong')).toBeNull();
  });

  it('renders assistant replies as GitHub-Flavored Markdown', () => {
    renderList([message('a1', 'assistant', [
      '## Result',
      '',
      'Use **bold** and `inline` code.',
      '',
      '- first',
      '- second',
      '',
      '| Name | Value |',
      '| --- | --- |',
      '| status | ready |',
      '',
      '```ts',
      'const ready = true;',
      '```',
      '',
      '[Documentation](https://example.com/docs)',
    ].join('\n'))]);

    const bubble = screen.getByTestId(TESTIDS.assistant.bubble('assistant'));
    expect(within(bubble).getByRole('heading', { level: 2, name: 'Result' })).toBeInTheDocument();
    expect(bubble.querySelector('strong')).toHaveTextContent('bold');
    expect(bubble.querySelector('code')).toHaveTextContent('inline');
    expect(within(bubble).getAllByRole('listitem')).toHaveLength(2);
    expect(within(bubble).getByRole('table')).toBeInTheDocument();
    expect(bubble.querySelector('pre code')).toHaveTextContent('const ready = true;');
    expect(within(bubble).getByRole('link', { name: 'Documentation' })).toHaveAttribute(
      'target',
      '_blank',
    );
    expect(within(bubble).getByRole('link', { name: 'Documentation' })).toHaveAttribute(
      'rel',
      'noreferrer',
    );
  });

  it('does not interpret raw HTML from assistant content', () => {
    renderList([message('a1', 'assistant', '<img src=x onerror="alert(1)">')]);

    const bubble = screen.getByTestId(TESTIDS.assistant.bubble('assistant'));
    expect(within(bubble).queryByRole('img')).toBeNull();
    expect(bubble).toHaveTextContent('<img src=x onerror="alert(1)">');
  });

  it('updates safely while a Markdown reply is streaming', () => {
    const view = renderList([message('a1', 'assistant', '**partial')]);
    expect(screen.getByTestId(TESTIDS.assistant.bubble('assistant'))).toHaveTextContent('**partial');

    view.rerender(
      <AssistantMessageList
        messages={[message('a1', 'assistant', '**complete**')]}
        isTyping
        error={null}
        activeThreadKey="chat:c1"
      />,
    );

    expect(
      screen.getByTestId(TESTIDS.assistant.bubble('assistant')).querySelector('strong'),
    ).toHaveTextContent('complete');
  });
});
```

- [ ] **Step 2: Run the focused test and confirm the expected red state**

Run:

```bash
cd frontend && npm test -- src/domains/assistant/ui/AssistantMessageList.test.tsx
```

Expected: the user-message test passes, while assistant heading/table/link and completed-stream formatting assertions fail because the bubble currently renders `text` directly.

### Task 2: Render Markdown only for assistant messages

**Files:**
- Modify: `frontend/src/domains/assistant/ui/AssistantMessageList.tsx`
- Test: `frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx`

- [ ] **Step 1: Import the shared Markdown renderer**

Replace the current shared import:

```tsx
import { TESTIDS } from '@shared/index';
```

with:

```tsx
import { MarkdownPreview, TESTIDS } from '@shared/index';
```

- [ ] **Step 2: Select the rendering path by message role**

In `Bubble`, retain the existing bubble layout and colors, but make whitespace behavior role-aware and replace the raw child expression:

```tsx
function Bubble({ role, text }: { role: ChatMessage['role']; text: string }): JSX.Element {
  const { token } = theme.useToken();
  const isUser = role === 'user';
  return (
    <div style={{ display: 'flex', justifyContent: isUser ? 'flex-end' : 'flex-start' }}>
      <div
        data-testid={TESTIDS.assistant.bubble(role)}
        style={{
          maxWidth: '80%',
          padding: '8px 12px',
          borderRadius: token.borderRadiusLG,
          whiteSpace: isUser ? 'pre-wrap' : 'normal',
          wordBreak: 'break-word',
          background: isUser ? token.colorPrimaryBg : token.colorBgContainer,
          border: `1px solid ${isUser ? token.colorPrimaryBorder : token.colorBorderSecondary}`,
          color: token.colorText,
        }}
      >
        {isUser ? text : (
          <MarkdownPreview markdown={text} className="assistant-message-markdown" />
        )}
      </div>
    </div>
  );
}
```

This preserves intentional newlines for user input and allows Markdown paragraphs/lists to control whitespace in assistant replies. Do not add `rehype-raw`: leaving raw HTML disabled is the security boundary exercised by the test.

- [ ] **Step 3: Run the focused test after the minimal implementation**

Run:

```bash
cd frontend && npm test -- src/domains/assistant/ui/AssistantMessageList.test.tsx
```

Expected: all four tests pass without React `act(...)` warnings or unhandled exceptions.

- [ ] **Step 4: Run the existing assistant composition tests**

Run:

```bash
cd frontend && npm test -- src/domains/assistant/ui/AssistantWindow.test.tsx src/domains/assistant/ui/AssistantMessageList.test.tsx
```

Expected: both test files pass, confirming that message rendering did not change chat/gate composition.

- [ ] **Step 5: Commit the rendering change**

```bash
git add frontend/src/domains/assistant/ui/AssistantMessageList.tsx frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx
git commit -m "feat(assistant): render replies as markdown"
```

### Task 3: Add compact, chat-scoped Markdown styles

**Files:**
- Modify: `frontend/src/styles/styles.css`
- Test: `frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx`

- [ ] **Step 1: Add chat-specific CSS without changing shared preview defaults**

Add the following block near the existing `.markdown-preview` rules in `frontend/src/styles/styles.css`:

```css
.assistant-message-markdown {
  min-width: 0;
  padding: 0;
  overflow-wrap: anywhere;
}

.assistant-message-markdown > :first-child {
  margin-top: 0;
}

.assistant-message-markdown > :last-child {
  margin-bottom: 0;
}

.assistant-message-markdown h1,
.assistant-message-markdown h2,
.assistant-message-markdown h3,
.assistant-message-markdown h4 {
  margin: 12px 0 6px;
  line-height: 1.3;
}

.assistant-message-markdown h1 {
  font-size: 1.35em;
}

.assistant-message-markdown h2 {
  font-size: 1.2em;
}

.assistant-message-markdown h3,
.assistant-message-markdown h4 {
  font-size: 1.05em;
}

.assistant-message-markdown p,
.assistant-message-markdown ul,
.assistant-message-markdown ol,
.assistant-message-markdown blockquote,
.assistant-message-markdown table,
.assistant-message-markdown .human-gate-markdown-code {
  margin: 0 0 8px;
}

.assistant-message-markdown ul,
.assistant-message-markdown ol {
  padding-left: 20px;
}

.assistant-message-markdown blockquote {
  padding-left: 10px;
  border-left: 3px solid var(--border);
  color: var(--text-muted);
}

.assistant-message-markdown .human-gate-markdown-inline-code {
  padding: 0 0.3em;
  border: 1px solid var(--border);
  border-radius: 4px;
  background: var(--surface);
  font-family: var(--font-mono, monospace);
  font-size: 0.9em;
}

.assistant-message-markdown .human-gate-markdown-code {
  max-width: 100%;
  white-space: pre;
}

.assistant-message-markdown table {
  display: block;
  max-width: 100%;
  overflow-x: auto;
  border-collapse: collapse;
}

.assistant-message-markdown th,
.assistant-message-markdown td {
  padding: 4px 8px;
  border: 1px solid var(--border);
  text-align: left;
}

.assistant-message-markdown a {
  overflow-wrap: anywhere;
}
```

All selectors must remain under `.assistant-message-markdown`; do not alter the global `.markdown-preview` spacing or the human-gate preview styles.

- [ ] **Step 2: Add a stable class assertion**

Extend the assistant Markdown test with:

```tsx
expect(bubble.querySelector('.assistant-message-markdown')).toBeInTheDocument();
```

This verifies the contract connecting the renderer to the scoped CSS without attempting to reproduce browser layout in jsdom.

- [ ] **Step 3: Run the focused tests and frontend static checks**

Run:

```bash
cd frontend && npm test -- src/domains/assistant/ui/AssistantMessageList.test.tsx
cd frontend && npm run typecheck
cd frontend && npm run lint
```

Expected: the test file passes; TypeScript and ESLint exit with code 0 and introduce no new diagnostics.

- [ ] **Step 4: Verify the production build**

Run:

```bash
cd frontend && npm run build
```

Expected: Vite completes the production build successfully. Existing bundle-size warnings, if any, may be recorded but must not be treated as evidence that a new error is acceptable.

- [ ] **Step 5: Perform visual verification in both themes**

Run:

```bash
cd frontend && npm run dev
```

Expected: Vite prints the local development URL and serves the application. With the normal local backend running, open the assistant and request a response containing a heading, paragraph, nested list, quote, inline code, fenced code block, wide table, and long link. Repeat the inspection after switching the application theme.

Acceptance criteria:

- User-authored `#`, `**`, and backticks remain visible as literal characters.
- Assistant headings and lists are visually distinct without creating oversized vertical gaps.
- Long code lines and wide tables scroll horizontally inside the bubble rather than widening the assistant window.
- Long URLs wrap instead of overflowing.
- The first and last Markdown blocks align with the bubble padding without extra outer whitespace.
- Light and dark themes retain readable text, borders, code backgrounds, and links.
- Partial streamed Markdown remains visible and becomes formatted when the closing syntax arrives.

- [ ] **Step 6: Commit the styling and test contract**

```bash
git add frontend/src/styles/styles.css frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx
git commit -m "ui(assistant): style markdown replies"
```

### Task 4: Final regression verification

**Files:**
- Verify only; no planned file changes.

- [ ] **Step 1: Run the complete frontend test suite**

Run:

```bash
cd frontend && npm test
```

Expected: all frontend Vitest suites pass with no newly introduced unhandled errors.

- [ ] **Step 2: Review the final diff for scope and safety**

Run:

```bash
git diff --check
git diff -- frontend/src/domains/assistant/ui/AssistantMessageList.tsx frontend/src/domains/assistant/ui/AssistantMessageList.test.tsx frontend/src/styles/styles.css
```

Expected: `git diff --check` prints nothing; the diff contains only assistant rendering, its tests, and chat-scoped CSS. Confirm there is no `rehype-raw`, `dangerouslySetInnerHTML`, backend contract change, or dependency change.

## Acceptance criteria

- Assistant messages render headings, emphasis, links, ordered/unordered lists, tables, quotes, inline code, and fenced code blocks.
- User messages retain their existing literal, newline-preserving rendering.
- GFM support comes from the existing shared `MarkdownPreview`; no duplicate parser or new dependency is introduced.
- Raw HTML from messages is not interpreted as DOM.
- External links open in a new tab with `rel="noreferrer"`.
- Streaming partial Markdown does not crash and formats correctly after completion.
- Markdown content stays within the assistant bubble in both light and dark themes.
- Focused tests, full frontend tests, typecheck, lint, and production build pass.
