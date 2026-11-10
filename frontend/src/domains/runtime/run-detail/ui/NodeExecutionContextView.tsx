/**
 * NodeExecutionContextView — state-less секция контекста исполнения ноды для
 * config-tab. Включает: таблицу Execution Context, список Produced Artifacts,
 * Skill Refs и Subagent Refs.
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx → config-tab, секция
 * `node-detail-config-meta` (строки 1134-1239).
 */

import { type ReactNode } from 'react';
import { Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { ExecutionContextRow } from '../model';

const { Text } = Typography;

export interface NodeExecutionContextViewProps {
  executionContextRows: ExecutionContextRow[];
  producedArtifacts: Array<Record<string, unknown>>;
  configuredSkillRefs: string[];
  configuredSubagentRefs: string[];
}

function renderExecutionContextValue(value: unknown, opts: { mono?: boolean } = {}): ReactNode {
  const { mono = false } = opts;
  if (value === null || value === undefined || value === '') {
    return '—';
  }
  if (typeof value === 'boolean') {
    return value ? 'true' : 'false';
  }
  if (typeof value === 'number') {
    return String(value);
  }
  if (typeof value === 'string') {
    return mono ? <span className="mono">{value}</span> : value;
  }
  return <pre className="code-block">{JSON.stringify(value, null, 2)}</pre>;
}

export function NodeExecutionContextView({
  executionContextRows,
  producedArtifacts,
  configuredSkillRefs,
  configuredSubagentRefs,
}: NodeExecutionContextViewProps): ReactNode {
  const { t } = useTranslation();
  if (
    executionContextRows.length === 0
    && producedArtifacts.length === 0
    && configuredSkillRefs.length === 0
    && configuredSubagentRefs.length === 0
  ) {
    return null;
  }
  return (
    <div className="node-detail-config-meta">
      {executionContextRows.length > 0 && (
        <div>
          <Text strong>{t('runInfo.executionContext')}</Text>
          <Table
            size="small"
            bordered
            pagination={false}
            scroll={{ x: 780 }}
            style={{ marginTop: 6 }}
            dataSource={executionContextRows}
            columns={[
              {
                title: '#',
                dataIndex: 'index',
                key: 'index',
                width: 48,
                render: (value) => <span className="mono">{value}</span>,
              },
              {
                title: t('runInfo.colType'),
                dataIndex: 'type',
                key: 'type',
                width: 140,
                render: (value) => renderExecutionContextValue(value, { mono: true }),
              },
              {
                title: t('runInfo.path'),
                dataIndex: 'path',
                key: 'path',
                render: (value) => renderExecutionContextValue(value, { mono: true }),
              },
              {
                title: t('runInfo.scope'),
                dataIndex: 'scope',
                key: 'scope',
                width: 96,
                render: (value) => renderExecutionContextValue(value, { mono: true }),
              },
              {
                title: t('runInfo.sourceNode'),
                dataIndex: 'sourceNodeId',
                key: 'sourceNodeId',
                width: 150,
                render: (value) => renderExecutionContextValue(value, { mono: true }),
              },
              {
                title: t('runInfo.required'),
                dataIndex: 'required',
                key: 'required',
                width: 90,
                render: (value) => renderExecutionContextValue(value),
              },
              {
                title: t('runInfo.transferMode'),
                dataIndex: 'transferMode',
                key: 'transferMode',
                width: 130,
                render: (value, row) => (value !== null && value !== undefined && value !== ''
                  ? <Tag>{value as ReactNode}</Tag>
                  : renderExecutionContextValue(row.raw)),
              },
            ]}
          />
        </div>
      )}
      {producedArtifacts.length > 0 && (
        <div>
          <Text strong>{t('runInfo.producedArtifacts')}</Text>
          <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
            {producedArtifacts.map((a, i) => {
              const label = a.artifact_key || a.artifactKey || a.scope;
              return (
                <li key={i}>
                  {label ? <Text code>{String(label)}</Text> : null}
                  {a.path ? <Text type="secondary">{label ? ' → ' : ''}{String(a.path)}</Text> : null}
                </li>
              );
            })}
          </ul>
        </div>
      )}
      {configuredSkillRefs.length > 0 && (
        <div>
          <Text strong>{t('runInfo.skillRefs')}</Text>
          <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
            {configuredSkillRefs.map((skillRef) => (
              <li key={skillRef}>
                <Text code>{skillRef}</Text>
              </li>
            ))}
          </ul>
        </div>
      )}
      {configuredSubagentRefs.length > 0 && (
        <div>
          <Text strong>{t('runInfo.subagentRefs')}</Text>
          <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
            {configuredSubagentRefs.map((subagentRef) => (
              <li key={subagentRef}>
                <Text code>{subagentRef}</Text>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
