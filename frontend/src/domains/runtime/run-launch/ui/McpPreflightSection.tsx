import { Alert, Button, Spin } from 'antd';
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
      description={preflight.error
        ? formatErrorMessage('', preflight.error, { maxReasonLength: 400 })
        : <ul>{preflight.issues.map((issue) => (
          <li key={`${issue.node_id}:${issue.mcp_ref}`}>
            {t('runLaunch.mcpIssue', {
              ref: issue.mcp_ref,
              nodeId: issue.node_id,
              reason: t(issue.code === 'MCP_REF_DISABLED'
                ? 'runLaunch.mcpDisabled' : 'runLaunch.mcpNotFound'),
            })}
          </li>
        ))}</ul>}
      action={<Button size="small" onClick={preflight.retry}>{t('common.retry')}</Button>}
    />
  );
}
