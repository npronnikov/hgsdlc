/**
 * VersionsSidePanel — левая боковая панель сo списком версий flow. Порт
 * строк 1118-1167 v1 (Card flow-debugger-side-card--versions).
 *
 * Домен: FlowDebugger. Не владеет state — все props приходят из композитора.
 * DOM/className 1:1 с v1.
 */

import { Button, Card, List, Space, Spin, Tag, Typography } from 'antd';
import { EyeInvisibleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';

import { isDraftVersion, timeAgo } from '../lib/flowDebuggerFormat';

const { Text } = Typography;

export interface VersionItem {
  version: string;
  status: string;
  canonical_name?: string;
  publication_status?: string;
  saved_at?: string;
  created_at?: string;
}

export interface VersionsSidePanelProps {
  versions: VersionItem[];
  applyingVersion: string | null;
  onVersionClick: (item: VersionItem) => void;
  onHide: () => void;
}

export function VersionsSidePanel({
  versions,
  applyingVersion,
  onVersionClick,
  onHide,
}: VersionsSidePanelProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Card className="flow-debugger-side-card flow-debugger-side-card--versions">
      <div className="flow-debugger-panel-head">
        <Text strong style={{ fontSize: 12 }}>{t('flowDebug.panelVersions')}</Text>
        <Button
          className="flow-debugger-hide-btn"
          type="text"
          size="small"
          icon={<EyeInvisibleOutlined />}
          onClick={onHide}
          title={t('flowDebug.hide')}
          aria-label={t('flowDebug.ariaHideVersionsPanel')}
        />
      </div>
      <div style={{ flex: 1, minHeight: 0, overflowY: 'auto' }}>
        <List
          size="small"
          dataSource={versions}
          locale={{ emptyText: t('flowDebug.emptyNoVersions') }}
          renderItem={(v) => {
            const isDrft = isDraftVersion(v);
            const isApplying = applyingVersion === v.version;
            return (
              <List.Item
                style={{ padding: '4px 12px', cursor: isApplying ? 'wait' : 'pointer' }}
                onClick={() => {
                  if (!isApplying) {
                    onVersionClick(v);
                  }
                }}
              >
                <Space direction="vertical" size={0}>
                  <Space size={4}>
                    <Tag color={isDrft ? 'orange' : 'green'} style={{ margin: 0, fontSize: 11 }}>
                      {v.status?.toUpperCase()}
                    </Tag>
                    <Text style={{ fontSize: 12 }}>v{v.version}</Text>
                    {isApplying && <Spin size="small" />}
                  </Space>
                  <Text type="secondary" style={{ fontSize: 11 }}>
                    {isDrft ? t('flowDebug.labelCurrentDraft') : t('flowDebug.labelClickToApply')} · {timeAgo(v.saved_at || v.created_at, t)}
                  </Text>
                </Space>
              </List.Item>
            );
          }}
        />
      </div>
    </Card>
  );
}
