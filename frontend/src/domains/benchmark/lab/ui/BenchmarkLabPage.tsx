/**
 * BenchmarkLabPage — композитор страницы Benchmark Lab. Тонкий (<400 строк R10):
 *   - state через useBenchmarkLab (один источник правды),
 *   - 5 таб-панелей (state-less) + диалог конфигурации,
 *   - портал в хедер (Run Benchmark button + Views dropdown + breadcrumb chip со статусом).
 *
 * Декомпозиция god-файла frontend/src/pages/BenchmarkLab.jsx (1899L) на 5 таб-компонентов.
 *
 * Логические блоки v1 → TS-компоненты:
 *   - BENCHMARK_LAB_PANELS + Views dropdown      → здесь (композитор)
 *   - Card «Versions» (1317-1398)                → LabVersionsTab
 *   - Card «Runs» (1400-1486)                    → LabRunsTab
 *   - Card «Workbench» + tabItems (1014-1543)    → LabWorkbenchTab (Graph/Results/Edit-A/Edit-B)
 *     + 1698-1744 (context menu + comment modal) → LabWorkbenchTab
 *   - Card «Run Info» (1547-1636)                → LabInfoTab
 *   - Card «Review Verdict» + Drawer (1638-1877) → LabVerdictTab
 *   - BenchmarkRunConfigDialog (отдельный jsx v1)→ BenchmarkRunConfigDialog
 *
 * DOM/className/data-testid 1:1 с v1 (R9).
 */

import { useCallback, useMemo } from 'react';
import { Button, Dropdown, Empty, Space, Spin, Tag } from 'antd';
import type { MenuProps } from 'antd';
import { DownOutlined, EyeInvisibleOutlined, EyeOutlined, PlayCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal, HeaderBreadcrumbChipsPortal } from '@app/shell';
import { useBenchmarkLab } from '../hooks';
import type { LabPanelKey } from '../model';
import {
  BENCHMARK_LAB_PANELS,
  benchmarkRunStatusColor,
  isCommentForRun,
} from '../model';
import { LabInfoTab } from './LabInfoTab';
import { LabRunsTab } from './LabRunsTab';
import { LabVerdictTab } from './LabVerdictTab';
import { LabVersionsTab } from './LabVersionsTab';
import { LabWorkbenchTab } from './LabWorkbenchTab';
import { BenchmarkRunConfigDialog } from './BenchmarkRunConfigDialog';

export function BenchmarkLabPage(): JSX.Element {
  const vm = useBenchmarkLab();
  const { t } = useTranslation();
  const { visiblePanels, hidePanel, showPanel } = vm;

  const panelLabel = useCallback((key: string): string => {
    switch (key) {
      case 'versions': return t('benchmark.panelVersions');
      case 'runs': return t('benchmark.panelRuns');
      case 'workbench': return t('benchmark.panelWorkbench');
      case 'info': return t('benchmark.panelRunInfo');
      case 'verdict': return t('benchmark.panelReviewVerdict');
      default: return key;
    }
  }, [t]);

  const viewsMenu = useMemo<MenuProps>(
    () => ({
      className: 'panels-dropdown-menu',
      items: [
        {
          key: 'show',
          type: 'group',
          label: t('benchmark.viewsShowGroup'),
          children: BENCHMARK_LAB_PANELS.map((panel) => {
            const visible = visiblePanels.includes(panel.key as LabPanelKey);
            return {
              key: panel.key,
              icon: (
                <span className={`flow-debugger-view-menu-icon ${visible ? 'is-visible' : 'is-hidden'}`}>
                  {visible ? <EyeOutlined /> : <EyeInvisibleOutlined />}
                </span>
              ),
              label: (
                <span className={`flow-debugger-view-menu-label ${visible ? 'is-visible' : 'is-hidden'}`}>
                  {panelLabel(panel.key)}
                </span>
              ),
            };
          }),
        },
      ],
      onClick: ({ key }) => {
        if (visiblePanels.includes(key as LabPanelKey)) {
          hidePanel(key as LabPanelKey);
        } else {
          showPanel(key as LabPanelKey);
        }
      },
    }),
    [visiblePanels, hidePanel, showPanel, t, panelLabel],
  );

  // derived markers (вычисляются один раз здесь, чтобы прокинуть в state-less таби).
  const contextMenuCommentExists = useMemo(() => {
    if (
      !vm.contextMenuState.open
      || !vm.contextMenuState.path
      || !vm.contextMenuState.side
      || !vm.contextMenuState.line
    ) {
      return false;
    }
    const runRef = vm.contextMenuState.side ? vm.runIdBySide[vm.contextMenuState.side] : null;
    return vm.lineComments.some(
      (item) => item.path === vm.contextMenuState.path
        && item.side === vm.contextMenuState.side
        && isCommentForRun(item.run_id, runRef, vm.selectedRun?.id)
        && item.line === vm.contextMenuState.line,
    );
  }, [vm.contextMenuState, vm.lineComments, vm.runIdBySide, vm.selectedRun?.id]);

  const hasAnyPanelVisible = vm.visiblePanels.length > 0;
  const showLeftColumn = vm.visiblePanels.includes('versions') || vm.visiblePanels.includes('runs');
  const showCenterColumn = vm.visiblePanels.includes('workbench');
  const showRightColumn = vm.visiblePanels.includes('info') || vm.visiblePanels.includes('verdict');

  if (vm.loading && !vm.benchCase) {
    return (
      <div style={{ display: 'flex', alignItems: 'center', justifyContent: 'center', height: '100%' }}>
        <Spin size="large" />
      </div>
    );
  }

  if (!vm.benchCase && !vm.loading) {
    return (
      <div style={{ padding: 24 }}>
        <Empty description={t('benchmark.caseNotFound', { caseId: vm.caseId })} />
      </div>
    );
  }

  return (
    <div className="bench-lab-page">
      <HeaderBreadcrumbChipsPortal>
        {vm.selectedRun && (
          <Tag color={benchmarkRunStatusColor(vm.selectedRun.status)}>
            {String(vm.selectedRun.status || '').toLowerCase()}
          </Tag>
        )}
      </HeaderBreadcrumbChipsPortal>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Space>
            <Button
              type="primary"
              icon={<PlayCircleOutlined />}
              onClick={() => vm.setConfigDialogOpen(true)}
            >
              {t('benchmark.runBenchmark')}
            </Button>
            <Dropdown trigger={['click']} menu={viewsMenu}>
              <Button>
                {t('benchmark.viewsButton')} <DownOutlined />
              </Button>
            </Dropdown>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="bench-lab-body">
        {showLeftColumn && (
          <div className="bench-lab-left">
            {vm.visiblePanels.includes('versions') && (
              <LabVersionsTab
                benchCase={vm.benchCase}
                selectedRun={vm.selectedRun}
                versionsA={vm.versionsA}
                versionsB={vm.versionsB}
                versionAId={vm.versionAId}
                versionBId={vm.versionBId}
                onHide={() => vm.hidePanel('versions')}
                applyVersionSelection={vm.applyVersionSelection}
              />
            )}

            {vm.visiblePanels.includes('runs') && (
              <LabRunsTab
                runs={vm.runs}
                selectedRunId={vm.selectedRunId}
                starting={vm.starting}
                onHide={() => vm.hidePanel('runs')}
                onSelectRun={vm.setSelectedRunId}
                onRerun={vm.handleRerun}
              />
            )}
          </div>
        )}

        {showCenterColumn && (
          <LabWorkbenchTab
            selectedRun={vm.selectedRun}
            isWorkbenchFullscreen={vm.isWorkbenchFullscreen}
            onHide={() => vm.hidePanel('workbench')}
            onToggleFullscreen={vm.toggleFullscreen}
            workbenchPanelRef={vm.workbenchPanelRef}
            centerTab={vm.centerTab}
            onCenterTabChange={(key) => vm.setCenterTab(key as never)}
            canOpenReviewPanel={vm.canOpenReviewPanel}
            onOpenReview={() => vm.setReviewPanelOpen(true)}
            graphArm={vm.graphArm}
            onGraphArmChange={vm.setGraphArm}
            selectedRuntimeRunId={vm.selectedRuntimeRunId}
            graphRuntimeRun={vm.graphRuntimeRun}
            graphNodeExecutions={vm.graphNodeExecutions}
            graphRunIsActive={vm.graphRunIsActive}
            isResultsReady={vm.isResultsReady}
            fileComparison={vm.fileComparison}
            diffFiles={vm.diffFiles}
            filteredResultFiles={vm.filteredResultFiles}
            resultTreeData={vm.resultTreeData}
            resultFileByPath={vm.resultFileByPath}
            resultsSelectedFilePath={vm.resultsSelectedFilePath}
            onResultsSelectedFilePath={vm.setResultsSelectedFilePath}
            resultsFileFilter={vm.resultsFileFilter}
            onResultsFileFilterChange={(value) => vm.setResultsFileFilter(value as never)}
            monacoTheme={vm.monacoTheme}
            onResultEditorMount={vm.onResultEditorMount}
            skillContentA={vm.skillContentA}
            skillContentB={vm.skillContentB}
            onSkillContentAChange={vm.setSkillContentA}
            onSkillContentBChange={vm.setSkillContentB}
            resourceVersionA={vm.resourceVersionA}
            resourceVersionB={vm.resourceVersionB}
            dirtyA={vm.dirtyA}
            dirtyB={vm.dirtyB}
            savingDraftA={vm.savingDraftA}
            savingDraftB={vm.savingDraftB}
            onSaveDraftA={() => vm.saveDraft({
              side: 'A',
              type: vm.benchCase?.artifact_type,
              id: vm.benchCase?.artifact_id,
              content: vm.skillContentA,
              meta: vm.artifactMetaA,
              versions: vm.versionsA,
              resourceVersion: vm.resourceVersionA,
            })}
            onSaveDraftB={() => vm.saveDraft({
              side: 'B',
              type: vm.benchCase?.artifact_type,
              id: vm.benchCase?.artifact_id_b,
              content: vm.skillContentB,
              meta: vm.artifactMetaB,
              versions: vm.versionsB,
              resourceVersion: vm.resourceVersionB,
            })}
            contextMenuState={vm.contextMenuState}
            contextMenuCommentExists={contextMenuCommentExists}
            canEditReview={vm.canEditReview}
            portalContainer={vm.portalContainer}
            onCloseContextMenu={vm.closeContextMenu}
            onOpenLineCommentDraft={vm.openLineCommentDraft}
            lineCommentDraft={vm.lineCommentDraft}
            onLineCommentDraftChange={vm.setLineCommentDraft}
            onSaveLineCommentDraft={vm.saveLineCommentDraft}
          />
        )}

        {showRightColumn && (
          <div className="bench-lab-right">
            {vm.visiblePanels.includes('info') && (
              <LabInfoTab
                selectedRun={vm.selectedRun}
                headerProjectName={vm.headerProjectName}
                runInfoInstruction={vm.runInfoInstruction}
                onHide={() => vm.hidePanel('info')}
              />
            )}

            {vm.visiblePanels.includes('verdict') && (
              <LabVerdictTab
                selectedRun={vm.selectedRun}
                verdictLineCommentsCount={vm.lineComments.length}
                onHide={() => vm.hidePanel('verdict')}
                reviewPanelOpen={vm.reviewPanelOpen}
                onCloseReview={() => vm.setReviewPanelOpen(false)}
                canOpenReviewPanel={vm.canOpenReviewPanel}
                canEditReview={vm.canEditReview}
                submittingVerdict={vm.submittingVerdict}
                commentGroups={vm.commentGroups}
                reviewComment={vm.reviewComment}
                onReviewCommentChange={vm.setReviewComment}
                onSubmitVerdict={vm.submitVerdict}
                onOpenLineCommentDraft={vm.openLineCommentDraft}
                onRemoveLineComment={vm.removeLineComment}
                onFocusLineComment={vm.focusLineComment}
                portalContainer={vm.portalContainer}
              />
            )}
          </div>
        )}

        {!hasAnyPanelVisible && (
          <div className="bench-lab-empty-panels">
            <Empty
              description={t('benchmark.allPanelsHidden')}
              image={Empty.PRESENTED_IMAGE_SIMPLE}
            />
          </div>
        )}
      </div>

      <BenchmarkRunConfigDialog
        open={vm.configDialogOpen}
        onClose={() => vm.setConfigDialogOpen(false)}
        starting={vm.starting}
        projects={vm.projects}
        projectId={vm.projectId}
        onProjectChange={vm.setProjectId}
        instruction={vm.instruction}
        onInstructionChange={vm.setInstruction}
        benchCase={vm.benchCase}
        versionsA={vm.versionsA}
        versionAId={vm.versionAId}
        onVersionAChange={vm.setVersionAId}
        versionsB={vm.versionsB}
        versionBId={vm.versionBId}
        onVersionBChange={vm.setVersionBId}
        onStart={vm.handleStartRun}
      />
    </div>
  );
}
