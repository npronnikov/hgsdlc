import { expect, it } from 'vitest';
import { defaultAgentSettingsJsonTemplate } from './settingsDefaults';

it('uses native Codex options when the server template is unavailable', () => {
  expect(JSON.parse(defaultAgentSettingsJsonTemplate('codex'))).toEqual({
    model: 'o4-mini',
    approval_policy: 'never',
    sandbox_mode: 'workspace-write',
    project_doc_fallback_filenames: ['CODEX.md'],
  });
});
