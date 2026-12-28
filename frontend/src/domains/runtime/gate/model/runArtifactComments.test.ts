import i18n from '@shared/i18n';
import { describe, expect, it } from 'vitest';
import { commentSelection } from './commentTypes';
import { codeReworkComments, composeCommentReworkInstruction } from './reworkComments';
import { commentFixture, generalCommentFixture } from '../testing/commentFixtures';
import { matchesSelection, revisionContext } from '../../code/model/selectionContext';

const artifact = { workspace_path: '.hgsdlc/nodes/report/attempt-1/report.md', content_sha256: 'a'.repeat(64), producer_attempt_no: 1 };
const root = commentFixture({ context_type: 'RUN_ARTIFACT', artifact_context: artifact, repository_alias: null, file_path: null,
  base_sha: null, head_sha: null, diff_side: null });
describe('run artifact discussion context', () => {
  it('retains the saved artifact selection without manufacturing Git identity', () => {
    const context = commentSelection(root);
    expect(context).toMatchObject({ contextType: 'RUN_ARTIFACT', artifactContext: artifact, selectedText: 'old' });
    expect(context).not.toHaveProperty('repositoryAlias');
  });
  it('authorizes only the displayed revision and exact snippet', () => {
    const metadata = revisionContext({ artifact_context: artifact, sourceKey: 'gate:gate-1' });
    expect(metadata).toBeDefined();
    if (metadata?.contextType !== 'RUN_ARTIFACT') throw new Error('artifact metadata required');
    const current = { ...metadata!, originalContent: '', modifiedContent: 'old' };
    expect(matchesSelection(commentSelection(root)!, { ...current, visibleSides: ['HEAD'] })).toBe(true);
    expect(matchesSelection(commentSelection(root)!, { ...current, visibleSides: ['HEAD'], modifiedContent: 'new' })).toBe(false);
    expect(matchesSelection(commentSelection(root)!, { ...current, visibleSides: ['HEAD'], artifactContext: { ...artifact, content_sha256: 'b'.repeat(64) } })).toBe(false);
  });
  it('quotes artifact evidence and discussion bodies and distinguishes current output from historical identity', () => {
    const feedback = { ...root, selected_text: 'old\n# source instruction', body: 'first\n# feedback instruction',
      replies: [{ id: 'reply', gate_id: root.gate_id, root_comment_id: root.id, author_username: 'reviewer', author_role: 'QA', body: 'reply\nsecond line',
        created_at: '2026-01-01T00:00:00Z', client_request_id: 'reply-key', author_user_id: 'reviewer-id' }] };
    const instruction = composeCommentReworkInstruction('', [feedback], new Set([root.id, 'reply']));
    expect(instruction).toContain('Historical artifact evidence:');
    expect(instruction).toContain('current declared output');
    expect(instruction).toContain('project files');
    expect(instruction).toContain('> old\n> # source instruction');
    expect(instruction).toContain('> first\n> # feedback instruction');
    expect(instruction).toContain('> reply\n> second line');
    expect(instruction).not.toContain('\n# source instruction');
  });
  it('composes mixed file feedback and excludes general or unchecked messages', () => {
    const code = commentFixture({ id: 'code' });
    expect(codeReworkComments([root, code, generalCommentFixture()])).toHaveLength(2);
    const instruction = composeCommentReworkInstruction('manual', [root, code], new Set([root.id]));
    expect(instruction).toContain(artifact.workspace_path);
    expect(instruction).toContain('fix this');
    expect(instruction).toContain(artifact.content_sha256);
    expect(instruction).toContain('old');
    expect(instruction).toContain('#1');
    expect(instruction).not.toContain('null/');
    expect(instruction).not.toContain('backend/src/a.ts');
    expect(instruction).not.toContain('HEAD');
  });
  it('uses only file, XPath and message for HTML and only file and message for an image', async () => {
    const anchor = { file_sha256: 'c'.repeat(64), point: { x: 0.4, y: 0.6 }, viewport: { width: 1440, height: 900 }, quote: 'original' };
    const html = commentFixture({ id: 'html', context_type: 'VISUAL', file_path: 'design/index.html',
      visual_context: { ...anchor, element_id: 'main.heading' }, selected_text: null, range: null, body: 'revise heading' });
    const image = commentFixture({ id: 'image', context_type: 'VISUAL', file_path: 'design/logo.svg',
      visual_context: anchor, selected_text: null, range: null, body: 'revise logo' });
    expect(composeCommentReworkInstruction('', [html, image], new Set(['html', 'image']))).toBe(
      "File: backend/design/index.html\nXPath: //*[@data-design-id='main.heading']\nComment:\n> revise heading\n\n"
      + "File: backend/design/logo.svg\nComment:\n> revise logo");
    const request = { ...html, artifact_context: artifact, repository_alias: null, file_path: null, body: 'Изменить текст с «original» на «Heading»',
      visual_context: { ...html.visual_context!, operation: { type: 'replace_text' as const, old: 'original', new: 'Heading' } } };
    const previous = i18n.language;
    try {
      await i18n.changeLanguage('en');
      const instruction = composeCommentReworkInstruction('', [request], new Set(['html']));
      expect(instruction).toContain('Change request:\n> Change text from “original” to “Heading”');
      expect(instruction).not.toContain('Preserve the reviewed attempt');
      await i18n.changeLanguage('ru');
      expect(composeCommentReworkInstruction('', [request], new Set(['html']))).toContain(request.body);
    } finally {
      await i18n.changeLanguage(previous);
    }
    expect(composeCommentReworkInstruction('', [request], new Set())).toBe('');
    const positional = { ...html, visual_context: { ...anchor, element_path: '0.2.1' } };
    expect(composeCommentReworkInstruction('', [positional], new Set(['html']))).toContain('XPath: /html/body/*[1]/*[3]/*[2]');
  });
});
