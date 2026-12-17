import { Alert, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import type { McpDiagnosticResult } from '../model';

interface Props {
  result: McpDiagnosticResult | null;
  administrator?: boolean;
}

export function McpDiagnosticsPanel({ result, administrator = false }: Props): JSX.Element | null {
  const { t } = useTranslation();
  if (!result) return null;
  const code = result.success ? undefined : result.error_code;
  const validation = !result.success && result.stage === 'CONFIGURATION' && !code ? result.error : undefined;
  let reason = code;
  if (!administrator && code === 'APPROVAL_PENDING') reason = 'PROJECT_APPROVAL_PENDING';
  return (
    <Space direction="vertical" style={{ width: '100%', marginTop: 16 }} data-testid="mcp-diagnostic-result">
      {result.agent && <strong>{result.agent}</strong>}
      {result.success ? (
        <Alert type="success" showIcon message={t('settingsPage.mcpDiagnosticConnected')} />
      ) : (
        <Alert type={['APPROVAL', 'UNSUPPORTED', 'BUSY'].includes(result.stage) ? 'warning' : 'error'} showIcon
          message={t(`settingsPage.mcpDiagnosticStages.${result.stage}`, { defaultValue: t('settingsPage.mcpDiagnosticFailure') })}
          description={reason ? t(`settingsPage.mcpDiagnosticReasons.${reason}`, { defaultValue: '' }) : validation}
        />
      )}
    </Space>
  );
}
