import { cleanup, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import { i18n } from '@shared/i18n';
import { RuntimeSettingsSection } from './RuntimeSettingsSection';

vi.mock('../hooks', () => ({ useCodingAgentModels: () => ({ modelOptions: [], modelsLoading: false }) }));
vi.mock('@shared/ui/MonacoEditor', () => ({ MonacoEditor: () => null }));
afterEach(cleanup);

describe('benchmark capacity status', () => {
  it.each([0, 2, undefined])('shows a reported count, including zero, but hides missing data: %s', async count => {
    await i18n.changeLanguage('en');
    render(<Form><RuntimeSettingsSection
      readOnly={false}
      codingAgentValue="qwen"
      onCodingAgentChange={vi.fn()}
      acpStatus={{ live_processes: 3, max_live_processes: 10, assistant_live_sessions: 1, benchmark_live_sessions: count }}
      agentSettingsDefaults=""
      monacoTheme="vs-dark"
      onLoadAgentCommandDefaults={vi.fn()}
      onLoadAgentSettingsDefaults={vi.fn()}
    /></Form>);
    if (count === undefined) expect(screen.queryByText(/^benchmarks:/)).not.toBeInTheDocument();
    else expect(screen.getByText(`benchmarks: ${count}`)).toBeInTheDocument();
    expect(screen.getByText('assistant 1')).toBeInTheDocument();
  });
});
