/**
 * NodeSkillsList — state-less секция «Skills used in this execution» (info-tab).
 * Отображает привязанные к AI-ноду скиллы + субагентов. Использует данные из
 * useNodeDetail (executionSkillRefs / executionSubagentRefs / skillContents).
 *
 * Источник: frontend/src/components/run/NodeDetailPanel.jsx → info-tab, секция
 * `node-detail-skills-section` (строки 1331-1381).
 */

import { type ReactNode } from 'react';
import { Collapse, Space, Spin, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import Editor from '@monaco-editor/react';
import { configureMonacoThemes } from '@shared/index';
import type { LoadedSkill } from '../model';

const { Text } = Typography;

export interface NodeSkillsListProps {
  monacoTheme: string;
  skillRefs: string[];
  subagentRefs: string[];
  skillContents: LoadedSkill[];
  loading: boolean;
  error: string;
}

export function NodeSkillsList({
  monacoTheme,
  skillRefs,
  subagentRefs,
  skillContents,
  loading,
  error,
}: NodeSkillsListProps): ReactNode {
  const { t } = useTranslation();
  return (
    <div className="node-detail-skills-section">
      <Text strong>{t('runDetail.skillsUsed')}</Text>
      {loading && <Spin size="small" />}
      {!loading && error && <Text type="danger">{error}</Text>}
      {!loading && !error && skillRefs.length === 0 && (
        <Text type="secondary">{t('runDetail.noSkillsAttached')}</Text>
      )}
      {!loading && !error && subagentRefs.length > 0 && (
        <div>
          <Text strong>{t('runDetail.subagentsUsed')}</Text>
          <ul style={{ margin: '4px 0 0', paddingLeft: 20 }}>
            {subagentRefs.map((subagentRef) => (
              <li key={subagentRef}>
                <Text code>{subagentRef}</Text>
              </li>
            ))}
          </ul>
        </div>
      )}
      {!loading && !error && skillContents.length > 0 && (
        <Collapse
          className="node-detail-skills-collapse"
          size="small"
          items={skillContents.map((skill, index) => ({
            key: `${skill.ref}-${index}`,
            label: (
              <Space size={8} wrap>
                <Text code>{skill.ref}</Text>
                {skill.path && <Text type="secondary">{skill.path}</Text>}
              </Space>
            ),
            children: skill.error ? (
              <Text type="danger">{skill.error}</Text>
            ) : (
              <div className="node-detail-skill-content">
                <Editor
                  height="100%"
                  language="markdown"
                  value={skill.textContent || t('runDetail.skillContentEmpty')}
                  beforeMount={configureMonacoThemes}
                  theme={monacoTheme}
                  options={{ readOnly: true, minimap: { enabled: false }, scrollBeyondLastLine: false, wordWrap: 'on' }}
                />
              </div>
            ),
          }))}
        />
      )}
    </div>
  );
}
