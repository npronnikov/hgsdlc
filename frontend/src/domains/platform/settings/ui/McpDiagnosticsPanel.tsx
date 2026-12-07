import { Alert, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import type { McpDiagnosticResult } from '../model';

interface Props {
  result: McpDiagnosticResult | null;
  error: string | null;
}

export function McpDiagnosticsPanel({ result, error }: Props): JSX.Element | null {
  const { t } = useTranslation();
  if (!result && !error) return null;
  return (
    <Space direction="vertical" style={{ width: '100%', marginTop: 16 }} data-testid="mcp-diagnostic-result">
      {result?.agent && <strong>{result.agent}</strong>}
      {result?.success ? (
        <Alert type="success" showIcon
          message={result.tool_count == null ? t('settingsPage.mcpDiagnosticConnected')
            : t('settingsPage.mcpDiagnosticToolCount', { count: result.tool_count })}
          description={result.agent === 'opencode' ? t('settingsPage.mcpDiagnosticOpenCodeFlowSetup') : undefined}
        />
      ) : (
        <Alert type={result?.stage === 'APPROVAL' || result?.stage === 'UNSUPPORTED' ? 'warning' : 'error'} showIcon
          message={result ? t(`settingsPage.mcpDiagnosticStages.${result.stage}`) : t('settingsPage.mcpDiagnosticFailure')}
          description={error || result?.error}
        />
      )}
      {result?.output && (
        <details>
          <summary>{t('settingsPage.mcpDiagnosticOutput')}</summary>
          <pre style={{ whiteSpace: 'pre-wrap', overflowWrap: 'anywhere' }}>{result.output}</pre>
        </details>
      )}
    </Space>
  );
}
