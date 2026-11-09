import { Alert, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatErrorMessage } from '@shared/index';
import type { UseMcpPreflightResult } from '../hooks/useMcpPreflight';

export function McpPreflightSection({ preflight }: { preflight: UseMcpPreflightResult }): JSX.Element | null {
  const { t } = useTranslation();
  if (preflight.loading) {
    return <div role="status"><Spin size="small" /> <span>{t('runLaunch.mcpChecking')}</span></div>;
  }
  if (!preflight.error && preflight.issues.length === 0) return null;

  return (
    <Alert
      type="error"
      showIcon
      className="run-launch-mcp-preflight"
      message={t('runLaunch.mcpUnavailable')}
      description={
        <span className="run-launch-mcp-preflight-details">
          {preflight.error
            ? formatErrorMessage('', preflight.error, { maxReasonLength: 400 })
            : preflight.issues.map((issue) => t('runLaunch.mcpIssue', {
              nodeId: issue.node_id,
              ref: issue.mcp_ref,
            })).join(', ')}
        </span>
      }
    />
  );
}
