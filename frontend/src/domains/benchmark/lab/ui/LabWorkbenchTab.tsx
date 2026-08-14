/**
 * LabWorkbenchTab — центральная карточка «Workbench» (3-колоночный layout).
 *
 * State-less: всё состояние + handlers приходят из useBenchmarkLab через Props.
 * Внутри — Card с Tabs (Graph/Results/Edit-A/Edit-B) + Review-button +
 * Context menu Results-редактора (line comments) + Modal правки линейного комментария.
 *
 * Содержимое табов вынесено в LabWorkbenchPanels.tsx (GraphTabContent/ResultsTabContent/
 * EditTabContent), чтобы композитор оставался компактным.
 *
 * Порт из pages/BenchmarkLab.jsx:1014-1269 (tabItems) + 1490-1543 (Card) +
 * 1698-1744 (context menu + comment modal). DOM/className/data-testid 1:1 с v1.
 */

import { createPortal } from 'react-dom';
import { Badge, Button, Card, Input, Modal, Space, Tabs, Typography } from 'antd';
import type { TabsProps } from 'antd';
import { CompressOutlined, ExpandOutlined, EyeInvisibleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type {
  LabBenchRun,
  LabContextMenuState,
  LabFileTreeNode,
  LabLineCommentDraft,
  LabResultFile,
  LabSide,
} from '../model';
import {
  GraphTabContent,
  ResultsTabContent,
  EditTabContent,
} from './LabWorkbenchPanels';

const { Text } = Typography;

interface LabWorkbenchTabProps {
  // workbench card state
  selectedRun: LabBenchRun | null;
  isWorkbenchFullscreen: boolean;
  onHide: () => void;
  onToggleFullscreen: () => void;
  workbenchPanelRef: React.RefObject<HTMLDivElement>;
  // center tabs
  centerTab: string;
  onCenterTabChange: (key: string) => void;
  // review button
  canOpenReviewPanel: boolean;
  onOpenReview: () => void;
  // graph
  graphArm: LabSide;
  onGraphArmChange: (value: LabSide) => void;
  selectedRuntimeRunId: string | null;
  graphRuntimeRun: unknown;
  graphNodeExecutions: unknown[];
  graphRunIsActive: boolean;
  // results
  isResultsReady: boolean;
  fileComparison: LabResultFile[];
  diffFiles: LabResultFile[];
  filteredResultFiles: Array<LabResultFile & { __different: boolean }>;
  resultTreeData: LabFileTreeNode[];
  resultFileByPath: Map<string, LabResultFile & { __different: boolean }>;
  resultsSelectedFilePath: string | null;
  onResultsSelectedFilePath: (path: string | null) => void;
  resultsFileFilter: string;
  onResultsFileFilterChange: (value: string) => void;
  monacoTheme: string;
  onResultEditorMount: (side: LabSide) => (editor: never, monaco: never) => void;
  // edit tabs
  skillContentA: string | null;
  skillContentB: string | null;
  onSkillContentAChange: (value: string | null) => void;
  onSkillContentBChange: (value: string | null) => void;
  resourceVersionA: number;
  resourceVersionB: number;
  dirtyA: boolean;
  dirtyB: boolean;
  savingDraftA: boolean;
  savingDraftB: boolean;
  onSaveDraftA: () => void;
  onSaveDraftB: () => void;
  // context menu + line comment modal
  contextMenuState: LabContextMenuState;
  contextMenuCommentExists: boolean;
  canEditReview: boolean;
  portalContainer: HTMLElement | null;
  onCloseContextMenu: () => void;
  onOpenLineCommentDraft: (side: LabSide, line: number, path: string) => void;
  lineCommentDraft: LabLineCommentDraft | null;
  onLineCommentDraftChange: React.Dispatch<React.SetStateAction<LabLineCommentDraft | null>>;
  onSaveLineCommentDraft: () => void;
}

export function LabWorkbenchTab(props: LabWorkbenchTabProps): JSX.Element {
  const { t } = useTranslation();
  const {
    selectedRun,
    isWorkbenchFullscreen,
    onHide,
    onToggleFullscreen,
    workbenchPanelRef,
    centerTab,
    onCenterTabChange,
    canOpenReviewPanel,
    onOpenReview,
    graphArm,
    onGraphArmChange,
    selectedRuntimeRunId,
    graphRuntimeRun,
    graphNodeExecutions,
    graphRunIsActive,
    isResultsReady,
    fileComparison,
    diffFiles,
    filteredResultFiles,
    resultTreeData,
    resultFileByPath,
    resultsSelectedFilePath,
    onResultsSelectedFilePath,
    resultsFileFilter,
    onResultsFileFilterChange,
    monacoTheme,
    onResultEditorMount,
    skillContentA,
    skillContentB,
    onSkillContentAChange,
    onSkillContentBChange,
    resourceVersionA,
    resourceVersionB,
    dirtyA,
    dirtyB,
    savingDraftA,
    savingDraftB,
    onSaveDraftA,
    onSaveDraftB,
    contextMenuState,
    contextMenuCommentExists,
    canEditReview,
    portalContainer,
    onCloseContextMenu,
    onOpenLineCommentDraft,
    lineCommentDraft,
    onLineCommentDraftChange,
    onSaveLineCommentDraft,
  } = props;

  const tabItems: TabsProps['items'] = [
    {
      key: 'graph',
      label: t('benchmark.tabGraph'),
      children: (
        <GraphTabContent
          selectedRun={selectedRun}
          graphArm={graphArm}
          onGraphArmChange={onGraphArmChange}
          selectedRuntimeRunId={selectedRuntimeRunId}
          graphRuntimeRun={graphRuntimeRun}
          graphNodeExecutions={graphNodeExecutions}
          graphRunIsActive={graphRunIsActive}
        />
      ),
    },
    ...(isResultsReady ? [{
      key: 'results',
      label: (
        <Space size={4}>
          <Badge status="processing" />
          <span>{fileComparison.length > 0 ? t('benchmark.tabResultsWithChanges', { count: diffFiles.length }) : t('benchmark.tabResults')}</span>
        </Space>
      ),
      children: (
        <ResultsTabContent
          selectedRun={selectedRun}
          filteredResultFiles={filteredResultFiles}
          resultTreeData={resultTreeData}
          resultFileByPath={resultFileByPath}
          resultsSelectedFilePath={resultsSelectedFilePath}
          onResultsSelectedFilePath={onResultsSelectedFilePath}
          resultsFileFilter={resultsFileFilter}
          onResultsFileFilterChange={onResultsFileFilterChange}
          monacoTheme={monacoTheme}
          onResultEditorMount={onResultEditorMount as never}
        />
      ),
    }] : []),
    {
      key: 'edit-a',
      label: t('benchmark.tabEditRunASkill'),
      children: (
        <EditTabContent
          skillContent={skillContentA}
          onSkillContentChange={onSkillContentAChange}
          resourceVersion={resourceVersionA}
          dirty={dirtyA}
          saving={savingDraftA}
          onSave={onSaveDraftA}
          monacoTheme={monacoTheme}
        />
      ),
    },
    {
      key: 'edit-b',
      label: t('benchmark.tabEditRunBSkill'),
      children: (
        <EditTabContent
          skillContent={skillContentB}
          onSkillContentChange={onSkillContentBChange}
          resourceVersion={resourceVersionB}
          dirty={dirtyB}
          saving={savingDraftB}
          onSave={onSaveDraftB}
          monacoTheme={monacoTheme}
        />
      ),
    },
  ];

  return (
    <div ref={workbenchPanelRef} className="bench-lab-center">
      <Card
        className="bench-lab-card bench-lab-card--center"
        size="small"
        title={(
          <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
            <Text strong style={{ fontSize: 12 }}>{t('benchmark.panelWorkbench')}</Text>
            <Space size={4}>
              <Button
                className="flow-debugger-hide-btn"
                type="text"
                size="small"
                icon={isWorkbenchFullscreen ? <CompressOutlined /> : <ExpandOutlined />}
                onClick={onToggleFullscreen}
                title={isWorkbenchFullscreen ? t('benchmark.exitFullscreen') : t('benchmark.fullscreen')}
                aria-label={isWorkbenchFullscreen ? t('benchmark.exitFullscreenWorkbenchAria') : t('benchmark.fullscreenWorkbenchAria')}
              />
              <Button
                className="flow-debugger-hide-btn"
                type="text"
                size="small"
                icon={<EyeInvisibleOutlined />}
                onClick={onHide}
                aria-label={t('benchmark.hideWorkbenchPanel')}
                title={t('benchmark.hideWorkbenchPanel')}
              />
            </Space>
          </div>
        )}
        styles={{ body: { padding: 0, display: 'flex', flexDirection: 'column', flex: '1 1 auto', minHeight: 0 } }}
      >
        <Tabs
          activeKey={centerTab}
          onChange={onCenterTabChange}
          items={tabItems}
          size="small"
          className="bench-lab-tabs"
          tabBarExtraContent={(
            <Button
              size="small"
              type="primary"
              onClick={onOpenReview}
              disabled={!canOpenReviewPanel}
              className="bench-lab-workbench-action-btn"
            >
              {String(selectedRun?.status || '').toUpperCase() === 'COMPLETED' ? t('benchmark.reviewReport') : t('benchmark.reviewPanel')}
            </Button>
          )}
          tabBarStyle={{ marginBottom: 0, paddingLeft: 12, paddingRight: 12 }}
        />
      </Card>

      {contextMenuState.open && canEditReview && portalContainer && createPortal(
        <div
          className="benchmark-editor-context-menu"
          style={{
            position: 'fixed',
            left: contextMenuState.x,
            top: contextMenuState.y,
            zIndex: 1500,
          }}
          onContextMenu={(event) => event.preventDefault()}
        >
          <Button
            type="text"
            onClick={() => {
              onCloseContextMenu();
              if (contextMenuState.side && contextMenuState.line && contextMenuState.path) {
                onOpenLineCommentDraft(contextMenuState.side, contextMenuState.line, contextMenuState.path);
              }
            }}
          >
            {contextMenuCommentExists ? t('benchmark.editLineComment') : t('benchmark.addLineComment')}
          </Button>
        </div>,
        portalContainer,
      )}

      <Modal
        title={t('benchmark.lineCommentTitle')}
        open={!!lineCommentDraft}
        getContainer={portalContainer || document.body}
        onCancel={() => onLineCommentDraftChange(null)}
        onOk={onSaveLineCommentDraft}
        okText={t('common.save')}
        okButtonProps={{ disabled: !canEditReview }}
      >
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Text>
            {lineCommentDraft?.path || '—'} • {lineCommentDraft?.side}:{lineCommentDraft?.line}
          </Text>
          <Input.TextArea
            rows={4}
            value={lineCommentDraft?.text || ''}
            onChange={(event) => onLineCommentDraftChange((prev) => (prev ? { ...prev, text: event.target.value } : prev))}
            disabled={!canEditReview}
            placeholder={t('benchmark.placeholderDescribeIssue')}
          />
          <Text type="secondary">{t('benchmark.leaveEmptyToRemove')}</Text>
        </Space>
      </Modal>
    </div>
  );
}
