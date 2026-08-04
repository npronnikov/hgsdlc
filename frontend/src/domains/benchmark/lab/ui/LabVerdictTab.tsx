/**
 * LabVerdictTab — карточка «Review Verdict» (правая колонка) + Drawer правки вердикта.
 *
 * State-less: всё приходит из useBenchmarkLab через Props.
 *
 * Порт из pages/BenchmarkLab.jsx:1638-1684 (карточка) + 1746-1877 (Drawer).
 * DOM/className/data-testid 1:1 с v1.
 */

import { Button, Card, Collapse, Drawer, Empty, Input, List, Space, Tag, Typography } from 'antd';
import {
  CheckCircleOutlined,
  CloseCircleOutlined,
  EyeInvisibleOutlined,
  MinusCircleOutlined,
} from '@ant-design/icons';
import {
  formatBenchmarkVerdictLabel,
  verdictColor,
} from '@domains/benchmark/lib';
import type {
  LabBenchRun,
  LabCommentGroup,
  LabLineComment,
} from '../model';

const { Text } = Typography;

interface LabVerdictTabProps {
  // card
  selectedRun: LabBenchRun | null;
  verdictLineCommentsCount: number;
  onHide: () => void;
  // drawer
  reviewPanelOpen: boolean;
  onCloseReview: () => void;
  canOpenReviewPanel: boolean;
  canEditReview: boolean;
  submittingVerdict: boolean;
  commentGroups: LabCommentGroup[];
  reviewComment: string;
  onReviewCommentChange: (value: string) => void;
  onSubmitVerdict: (verdict: string) => void;
  onOpenLineCommentDraft: (side: 'A' | 'B', line: number, path: string) => void;
  onRemoveLineComment: (comment: LabLineComment) => void;
  onFocusLineComment: (comment: LabLineComment) => void;
  portalContainer: HTMLElement | null;
}

export function LabVerdictTab({
  selectedRun,
  verdictLineCommentsCount,
  onHide,
  reviewPanelOpen,
  onCloseReview,
  canOpenReviewPanel,
  canEditReview,
  submittingVerdict,
  commentGroups,
  reviewComment,
  onReviewCommentChange,
  onSubmitVerdict,
  onOpenLineCommentDraft,
  onRemoveLineComment,
  onFocusLineComment,
  portalContainer,
}: LabVerdictTabProps): JSX.Element {
  return (
    <>
      <Card
        className="bench-lab-card bench-lab-card--review"
        size="small"
        title={(
          <div className="flow-debugger-panel-head flow-debugger-panel-head--card-title">
            <Text strong style={{ fontSize: 12 }}>Review Verdict</Text>
            <Button
              className="flow-debugger-hide-btn"
              type="text"
              size="small"
              icon={<EyeInvisibleOutlined />}
              onClick={onHide}
              aria-label="Hide review verdict panel"
              title="Hide review verdict panel"
            />
          </div>
        )}
      >
        <div className="bench-lab-card-content">
          {!selectedRun ? (
            <Empty description="Select a run" image={Empty.PRESENTED_IMAGE_SIMPLE} />
          ) : (
            <div className="bench-lab-info">
              <div className="bench-lab-info-section">
                <Text type="secondary">Verdict</Text>
                {selectedRun.human_verdict ? (
                  <Text style={{ whiteSpace: 'normal', lineHeight: 1.35 }}>
                    {formatBenchmarkVerdictLabel(selectedRun.human_verdict, selectedRun)}
                  </Text>
                ) : (
                  <Text>No verdict yet</Text>
                )}
              </div>
              <div className="bench-lab-info-row">
                <Text type="secondary">Review comment</Text>
                <Text>{selectedRun.review_comment || '—'}</Text>
              </div>
              <div className="bench-lab-info-row">
                <Text type="secondary">Line comments</Text>
                <Text>{verdictLineCommentsCount}</Text>
              </div>
            </div>
          )}
        </div>
      </Card>

      <Drawer
        title="Review & Verdict"
        placement="right"
        width={460}
        getContainer={portalContainer || document.body}
        open={reviewPanelOpen}
        onClose={onCloseReview}
        footer={canEditReview ? (
          <Space direction="vertical" size={8} style={{ width: '100%' }}>
            <Text className="muted">Verdict</Text>
            <div className="benchmark-verdict-actions">
              <Button
                type="primary"
                icon={<CheckCircleOutlined />}
                onClick={() => onSubmitVerdict('SKILL_USEFUL')}
                loading={submittingVerdict}
              >
                Skill useful
              </Button>
              <Button
                danger
                icon={<CloseCircleOutlined />}
                onClick={() => onSubmitVerdict('SKILL_NOT_HELPFUL')}
                loading={submittingVerdict}
              >
                Skill not helpful
              </Button>
              <Button
                icon={<MinusCircleOutlined />}
                onClick={() => onSubmitVerdict('NEUTRAL')}
                loading={submittingVerdict}
              >
                Neutral
              </Button>
            </div>
          </Space>
        ) : null}
      >
        {canOpenReviewPanel ? (
          <Space direction="vertical" size={12} style={{ width: '100%' }}>
            <Text className="muted">Review comments</Text>
            {canEditReview && (
              <Text type="secondary">Right click in Results editor and choose &quot;Add line comment&quot;.</Text>
            )}
            {commentGroups.length === 0 ? (
              <List
                size="small"
                bordered
                locale={{ emptyText: 'No line comments yet.' }}
                dataSource={[]}
              />
            ) : (
              <Collapse
                className="benchmark-comments-collapse"
                items={commentGroups.map((group) => ({
                  key: group.key,
                  label: `${group.side} • ${group.path}`,
                  extra: <Text type="secondary" className="mono">{group.runRef}</Text>,
                  children: (
                    <List
                      size="small"
                      dataSource={group.comments}
                      renderItem={(item) => (
                        <List.Item
                          actions={[
                            <Button key="jump" type="link" size="small" onClick={() => onFocusLineComment(item)}>
                              Jump
                            </Button>,
                            canEditReview ? (
                              <Button
                                key="edit"
                                type="link"
                                size="small"
                                onClick={() => onOpenLineCommentDraft(item.side, item.line, item.path)}
                              >
                                Edit
                              </Button>
                            ) : null,
                            canEditReview ? (
                              <Button
                                key="delete"
                                type="link"
                                danger
                                size="small"
                                onClick={() => onRemoveLineComment(item)}
                              >
                                Delete
                              </Button>
                            ) : null,
                          ].filter(Boolean)}
                        >
                          <List.Item.Meta
                            title={`${item.side}:${item.line}`}
                            description={item.text}
                          />
                        </List.Item>
                      )}
                    />
                  ),
                }))}
              />
            )}

            <Text className="muted">General comment</Text>
            <Input.TextArea
              rows={5}
              value={reviewComment}
              onChange={(event) => onReviewCommentChange(event.target.value)}
              placeholder="Overall conclusion and important observations"
              disabled={!canEditReview}
            />

            {String(selectedRun?.status || '').toUpperCase() === 'COMPLETED' && (
              <>
                <Text className="muted">Saved verdict</Text>
                {selectedRun?.human_verdict ? (
                  <Tag
                    color={verdictColor(selectedRun.human_verdict)}
                    style={{ fontSize: 14, padding: '4px 12px' }}
                  >
                    {formatBenchmarkVerdictLabel(selectedRun.human_verdict, selectedRun)}
                  </Tag>
                ) : (
                  <Text>No verdict submitted.</Text>
                )}
              </>
            )}
          </Space>
        ) : (
          <Text type="secondary">Verdict becomes available after run comparison is ready.</Text>
        )}
      </Drawer>
    </>
  );
}
