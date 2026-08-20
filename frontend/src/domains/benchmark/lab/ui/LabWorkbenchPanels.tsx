/**
 * LabWorkbenchPanels — содержимое табов Graph/Results/Edit-A/Edit-B центральной панели
 * Workbench. Вынесено из LabWorkbenchTab.tsx, чтобы композитор оставался под R10
 * лимитом 500 строк.
 *
 * Все компоненты — state-less: данные приходят пропсами из useBenchmarkLab.
 *
 * Порт из pages/BenchmarkLab.jsx:1014-1269 (часть tabItems). DOM/className/data-testid 1:1 с v1.
 */

import { type ReactNode } from 'react';
import { Button, Card, Empty, Segmented, Space, Tag, Tree, Typography } from 'antd';
import Editor from '@monaco-editor/react';
import { useTranslation } from 'react-i18next';
import { LiveGraph } from '@domains/runtime/flow-graph';
import { configureMonacoThemes, detectLanguage } from '@shared/index';
import type {
  AnyRecord,
  LabBenchRun,
  LabFileTreeNode,
  LabResultFile,
  LabSide,
} from '../model';
import { FILE_FILTER_OPTIONS, formatBytes, shortId } from '../model';

const { Text } = Typography;

export type ResultFileWithMeta = LabResultFile & { __different: boolean };

interface ResultEditorMount {
  (side: LabSide): (editor: AnyRecord, monaco: AnyRecord) => void;
}

function renderResultPane(
  side: LabSide,
  selectedResultFile: ResultFileWithMeta | null,
  selectedResultLanguage: string,
  monacoTheme: string,
  onResultEditorMount: ResultEditorMount,
  t: (key: string, options?: Record<string, unknown>) => string,
): ReactNode {
  if (!selectedResultFile) {
    return <div className="benchmark-pane-empty">{t('benchmark.selectFileToCompare')}</div>;
  }
  const isA = side === 'A';
  const exists = isA ? selectedResultFile.exists_a : selectedResultFile.exists_b;
  const binary = isA ? selectedResultFile.binary_a : selectedResultFile.binary_b;
  const content = isA ? selectedResultFile.content_a : selectedResultFile.content_b;
  if (binary) {
    return <div className="benchmark-pane-empty">{t('benchmark.binaryFile')}</div>;
  }
  if (!exists) {
    return (
      <div className="benchmark-pane-empty">
        {isA ? t('benchmark.fileNotInRunA') : t('benchmark.fileNotInRunB')}
      </div>
    );
  }
  return (
    <div className="benchmark-editor-wrap">
      <Editor
        height="100%"
        beforeMount={configureMonacoThemes}
        language={selectedResultLanguage}
        value={content || ''}
        theme={monacoTheme}
        options={{
          readOnly: true,
          contextmenu: false,
          minimap: { enabled: false },
          scrollBeyondLastLine: false,
          wordWrap: 'off',
          glyphMargin: true,
          fontSize: 13,
          automaticLayout: true,
          scrollbar: { vertical: 'auto', horizontal: 'auto', verticalScrollbarSize: 10, horizontalScrollbarSize: 10 },
        }}
        // monaco типы ослаблены на границе домена (AnyRecord), как в runtime/run-detail.
        onMount={onResultEditorMount(side) as never}
      />
    </div>
  );
}

export function handleEditEditorMount(editor: unknown, monaco: unknown): void {
  configureMonacoThemes(monaco as never);
  const onKeyDown = (editor as {
    onKeyDown?: (cb: (event: { stopPropagation: () => void }) => void) => void;
  }).onKeyDown;
  onKeyDown?.((event) => {
    event.stopPropagation();
  });
}

// ───────── Graph tab content ─────────

export interface GraphTabContentProps {
  selectedRun: LabBenchRun | null;
  graphArm: LabSide;
  onGraphArmChange: (value: LabSide) => void;
  selectedRuntimeRunId: string | null;
  graphRuntimeRun: unknown;
  graphNodeExecutions: unknown[];
  graphRunIsActive: boolean;
}

export function GraphTabContent({
  selectedRun,
  graphArm,
  onGraphArmChange,
  selectedRuntimeRunId,
  graphRuntimeRun,
  graphNodeExecutions,
  graphRunIsActive,
}: GraphTabContentProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="bench-lab-tab-content">
      {selectedRun ? (
        <div style={{ height: '100%', display: 'flex', flexDirection: 'column', minHeight: 0 }}>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8 }}>
            <Space size={8}>
              {selectedRun.run_b_id ? (
                <Segmented
                  size="small"
                  value={graphArm}
                  onChange={(value) => onGraphArmChange(value as LabSide)}
                  options={[
                    { label: t('benchmark.runA'), value: 'A' },
                    { label: t('benchmark.runB'), value: 'B' },
                  ]}
                />
              ) : (
                <Tag style={{ margin: 0 }}>{t('benchmark.runA')}</Tag>
              )}
              {selectedRuntimeRunId && (
                <Text type="secondary" style={{ fontSize: 12 }}>#{shortId(selectedRuntimeRunId)}</Text>
              )}
            </Space>
          </div>
          <div style={{ flex: 1, minHeight: 0 }}>
            {(graphRuntimeRun as { flow_snapshot?: unknown } | null)?.flow_snapshot ? (
              <LiveGraph
                flowSnapshot={(graphRuntimeRun as { flow_snapshot: unknown }).flow_snapshot as never}
                nodeExecutions={graphNodeExecutions as never}
                activeNodeId={(graphRuntimeRun as { current_node_id?: string })?.current_node_id ?? null}
                isActive={graphRunIsActive}
                initialDirection="TB"
              />
            ) : (
              <Empty
                description={selectedRuntimeRunId ? t('benchmark.loadingRuntimeGraph') : t('benchmark.selectRunToViewGraph')}
                image={Empty.PRESENTED_IMAGE_SIMPLE}
                style={{ marginTop: 56 }}
              />
            )}
          </div>
        </div>
      ) : (
        <Empty description={t('benchmark.selectRunToViewGraph')} image={Empty.PRESENTED_IMAGE_SIMPLE} />
      )}
    </div>
  );
}

// ───────── Results tab content ─────────

export interface ResultsTabContentProps {
  selectedRun: LabBenchRun | null;
  filteredResultFiles: ResultFileWithMeta[];
  resultTreeData: LabFileTreeNode[];
  resultFileByPath: Map<string, ResultFileWithMeta>;
  resultsSelectedFilePath: string | null;
  onResultsSelectedFilePath: (path: string | null) => void;
  resultsFileFilter: string;
  onResultsFileFilterChange: (value: string) => void;
  monacoTheme: string;
  onResultEditorMount: ResultEditorMount;
}

export function ResultsTabContent({
  selectedRun,
  filteredResultFiles,
  resultTreeData,
  resultFileByPath,
  resultsSelectedFilePath,
  onResultsSelectedFilePath,
  resultsFileFilter,
  onResultsFileFilterChange,
  monacoTheme,
  onResultEditorMount,
}: ResultsTabContentProps): JSX.Element {
  const { t } = useTranslation();
  const selectedResultFile = resultsSelectedFilePath
    ? resultFileByPath.get(resultsSelectedFilePath) || null
    : null;
  const selectedResultLanguage = detectLanguage(selectedResultFile?.path || '');

  const filterOptions = FILE_FILTER_OPTIONS.map((opt) => ({
    value: opt.value,
    label:
      opt.value === 'different' ? t('benchmark.filterDifferent')
        : opt.value === 'all' ? t('benchmark.filterAll')
        : t('benchmark.filterSame'),
  }));

  return (
    <div className="bench-lab-tab-content">
      <div className="bench-lab-results-layout">
        <Card
          size="small"
          title={t('benchmark.cardFiles')}
          className="benchmark-files-card bench-lab-results-files-card"
          extra={(
            <Segmented
              size="small"
              value={resultsFileFilter}
              onChange={(value) => onResultsFileFilterChange(value as string)}
              options={filterOptions}
            />
          )}
          styles={{ body: { height: '100%', minHeight: 0, overflow: 'auto' } }}
        >
          {filteredResultFiles.length === 0 ? (
            <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('benchmark.noFilesForFilter')} />
          ) : (
            <Tree
              treeData={resultTreeData}
              selectedKeys={resultsSelectedFilePath ? [resultsSelectedFilePath] : []}
              defaultExpandAll
              titleRender={(node) => {
                if (!node.isLeaf) {
                  return <span>{node.title}</span>;
                }
                const file = node.key ? resultFileByPath.get(String(node.key)) : undefined;
                const sizeA = file?.exists_a ? formatBytes(file?.size_bytes_a) : '—';
                const sizeB = file?.exists_b ? formatBytes(file?.size_bytes_b) : '—';
                return (
                  <span className="benchmark-file-tree-row">
                    <span className="benchmark-file-tree-name">{node.title}</span>
                    <span className="benchmark-file-tree-meta">
                      {file?.__different ? <Tag color="red">{t('benchmark.tagDiff')}</Tag> : <Tag>{t('benchmark.tagSame')}</Tag>}
                      <span>A: {sizeA}</span>
                      <span>B: {sizeB}</span>
                    </span>
                  </span>
                );
              }}
              onSelect={(keys) => {
                const key = keys?.[0];
                if (typeof key === 'string' && resultFileByPath.has(key)) {
                  onResultsSelectedFilePath(key);
                }
              }}
            />
          )}
        </Card>
        <Card
          size="small"
          className="benchmark-viewer-card bench-lab-results-viewer-card"
          title={selectedResultFile ? selectedResultFile.path : t('benchmark.cardFileContent')}
          styles={{ body: { padding: 0, height: '100%', minHeight: 0, overflow: 'hidden' } }}
        >
          <div className="benchmark-columns">
            <div className="benchmark-column benchmark-column-left">
              <div className="benchmark-column-head">
                <Text strong>{selectedRun?.artifact_id ? t('benchmark.runAWithArtifact', { artifact: selectedRun.artifact_id }) : t('benchmark.runA')}</Text>
                <Tag>{selectedResultFile?.status_a || t('benchmark.tagUnchanged')}</Tag>
              </div>
              {renderResultPane('A', selectedResultFile, selectedResultLanguage, monacoTheme, onResultEditorMount, t)}
            </div>
            <div className="benchmark-column">
              <div className="benchmark-column-head">
                <Text strong>{selectedRun?.artifact_id_b ? t('benchmark.runBWithArtifact', { artifact: selectedRun.artifact_id_b }) : t('benchmark.runB')}</Text>
                <Tag>{selectedResultFile?.status_b || t('benchmark.tagUnchanged')}</Tag>
              </div>
              {renderResultPane('B', selectedResultFile, selectedResultLanguage, monacoTheme, onResultEditorMount, t)}
            </div>
          </div>
        </Card>
      </div>
    </div>
  );
}

// ───────── Edit tab content ─────────

export interface EditTabContentProps {
  skillContent: string | null;
  onSkillContentChange: (value: string | null) => void;
  resourceVersion: number;
  dirty: boolean;
  saving: boolean;
  onSave: () => void;
  monacoTheme: string;
}

export function EditTabContent({
  skillContent,
  onSkillContentChange,
  resourceVersion,
  dirty,
  saving,
  onSave,
  monacoTheme,
}: EditTabContentProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="bench-lab-tab-content">
      {skillContent !== null ? (
        <>
          <div style={{ display: 'flex', justifyContent: 'space-between', alignItems: 'center', marginBottom: 8, gap: 8 }}>
            <Text type="secondary" style={{ fontSize: 12 }}>
              resource_version: {resourceVersion}{dirty ? ` • ${t('benchmark.unsaved')}` : ''}
            </Text>
            <Button size="small" type="primary" loading={saving} onClick={onSave}>
              {t('benchmark.saveDraft')}
            </Button>
          </div>
          <div style={{ flex: 1, minHeight: 0 }}>
            <Editor
              defaultLanguage="markdown"
              value={skillContent}
              theme={monacoTheme}
              options={{
                readOnly: false,
                minimap: { enabled: false },
                fontSize: 12,
                wordWrap: 'on',
                scrollBeyondLastLine: false,
                acceptSuggestionOnCommitCharacter: false,
              }}
              onMount={handleEditEditorMount as never}
              onChange={(value) => onSkillContentChange(value ?? '')}
            />
          </div>
        </>
      ) : (
        <Empty description={t('benchmark.noContentAvailable')} image={Empty.PRESENTED_IMAGE_SIMPLE} />
      )}
    </div>
  );
}
