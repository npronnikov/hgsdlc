/**
 * Общий презентационный хром центральной карточки (graph-shell + center-card +
 * panel-head с fullscreen/hide + таб-полоса). Потребители: run-console, flow-debug.
 * Инлайн-стили табов и классы 1:1 с v1; tabTestId опционален (undefined → без
 * data-testid, как во flow-debug).
 */

import { type ReactNode, type RefObject } from 'react';
import { Button, Card, Space, Typography } from 'antd';
import { CompressOutlined, ExpandOutlined, EyeInvisibleOutlined } from '@ant-design/icons';

const { Text } = Typography;

export interface CenterCardShellProps {
  panelRef: RefObject<HTMLDivElement>;
  title: string;
  isFullscreen: boolean;
  onToggleFullscreen: () => void;
  fullscreenTitle: string;
  exitFullscreenTitle: string;
  fullscreenAria: string;
  exitFullscreenAria: string;
  onHide?: () => void;
  hideTitle?: string;
  hideAria?: string;
  tabs: Array<{ key: string; label: ReactNode }>;
  activeTab: string;
  onTabChange: (key: string) => void;
  tabTestId?: (key: string) => string;
  children: ReactNode;
}

export function CenterCardShell(props: CenterCardShellProps): JSX.Element {
  const {
    panelRef,
    title,
    isFullscreen,
    onToggleFullscreen,
    fullscreenTitle,
    exitFullscreenTitle,
    fullscreenAria,
    exitFullscreenAria,
    onHide,
    hideTitle,
    hideAria,
    tabs,
    activeTab,
    onTabChange,
    tabTestId,
    children,
  } = props;
  return (
    <div ref={panelRef} className="flow-debugger-graph-shell">
      <Card className="flow-debugger-center-card">
        <div className="flow-debugger-panel-head">
          <Text strong style={{ fontSize: 12 }}>{title}</Text>
          <Space size={4}>
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={isFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
              onClick={onToggleFullscreen}
              title={isFullscreen ? exitFullscreenTitle : fullscreenTitle}
              aria-label={isFullscreen ? exitFullscreenAria : fullscreenAria}
            />
            {onHide && (
              <Button
                className="flow-debugger-hide-btn"
                type="text"
                size="small"
                icon={<EyeInvisibleOutlined />}
                onClick={onHide}
                title={hideTitle}
                aria-label={hideAria}
              />
            )}
          </Space>
        </div>
        <div style={{ display: 'flex', borderBottom: '1px solid var(--border)', padding: '0 4px', flexShrink: 0 }}>
          {tabs.map((tab) => (
            <div
              key={tab.key}
              data-testid={tabTestId?.(tab.key)}
              style={{
                padding: '8px 12px',
                cursor: 'pointer',
                fontSize: 13,
                borderBottom: activeTab === tab.key ? '2px solid #1677ff' : '2px solid transparent',
                color: activeTab === tab.key ? '#1677ff' : undefined,
                userSelect: 'none',
              }}
              onClick={() => onTabChange(tab.key)}
            >
              {tab.label}
            </div>
          ))}
        </div>
        {children}
      </Card>
    </div>
  );
}
