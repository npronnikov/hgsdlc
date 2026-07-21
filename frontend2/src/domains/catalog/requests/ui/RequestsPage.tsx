/**
 * RequestsPage — список publication requests с approve/reject/retry.
 * Порт дословный из frontend/src/pages/Requests.jsx.
 *
 * Структура DOM / className / тексты сохранены 1:1. State — в useRequests; здесь только рендер.
 * Guard RequireAnyRole(['ADMIN','FLOW_CONFIGURATOR']) уже сработал в routes.tsx (указано в задаче);
 * но мы дублируем проверку canModerate для случая прямого захода — Alert type="warning".
 */

import { Alert, Button, Card, Input, Modal, Select, Space, Table, Tag, Tooltip, Typography } from 'antd';
import type { ColumnsType } from 'antd/es/table';
import {
  CheckOutlined,
  CloseOutlined,
  RedoOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag } from '@shared/index';
import { useRequests } from '../hooks/useRequests';
import { STATUS_OPTIONS, type PublicationRequestRow } from '../hooks';

const { Text } = Typography;

function formatTs(value: string): string {
  if (!value) return '—';
  try {
    return new Date(value).toLocaleString();
  } catch {
    return value;
  }
}

export function RequestsPage(): JSX.Element {
  const vm = useRequests();

  if (!vm.canModerate) {
    return (
      <div className="cards-page requests-page">
        <Alert
          type="warning"
          showIcon
          message="Access denied"
          description="Approver role is required to review publication requests."
        />
      </div>
    );
  }

  const columns: ColumnsType<PublicationRequestRow> = [
    {
      title: 'Request',
      key: 'request',
      render: (_: unknown, row) => (
        <div className="requests-entity-cell">
          <div className="requests-entity-main">{row.canonicalName || `${row.entityId}@${row.version}`}</div>
          <div className="requests-entity-meta">
            <Tag className="requests-type-tag">{String(row.entityType || 'entity').toUpperCase()}</Tag>
            <span className="mono">v{row.version}</span>
            <span className="mono">by {row.author || 'unknown'}</span>
          </div>
        </div>
      ),
    },
    {
      title: 'Publication',
      key: 'status',
      width: 180,
      render: (_: unknown, row) => <StatusTag value={row.status || 'draft'} />,
    },
    {
      title: 'Approvals',
      key: 'approvals',
      width: 130,
      render: (_: unknown, row) => (
        <div className="requests-approval-pill">
          <span>{row.approvalCount}</span>
          <span className="requests-divider">/</span>
          <span>{row.requiredApprovals}</span>
        </div>
      ),
    },
    {
      title: 'Updated',
      dataIndex: 'updatedAt',
      key: 'updated_at',
      width: 190,
      render: (value: string) => <span className="mono">{formatTs(value)}</span>,
    },
    {
      title: 'Action',
      key: 'action',
      width: 220,
      render: (_: unknown, row) => {
        if (row.status === 'pending_approval') {
          return (
            <Space>
              <Button size="small" type="default" danger onClick={() => vm.openRejectDialog(row)} icon={<CloseOutlined />}>Reject</Button>
              <Button size="small" type="default" onClick={() => { void vm.approve(row); }} icon={<CheckOutlined />}>Approve</Button>
            </Space>
          );
        }
        if (row.status === 'failed') {
          return <Button size="small" onClick={() => { void vm.retry(row); }} icon={<RedoOutlined />}>Retry</Button>;
        }
        return <Text type="secondary">—</Text>;
      },
    },
  ];

  return (
    <div className="cards-page requests-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls requests-header">
          <Space wrap>
            <Input
              allowClear
              value={vm.searchText}
              onChange={(event) => vm.setSearchText(event.target.value)}
              placeholder="Search id, canonical, author, branch"
              prefix={<SearchOutlined />}
              style={{ width: 280 }}
            />
            <Select
              allowClear
              style={{ width: 220 }}
              value={vm.statusFilter}
              onChange={(value) => vm.setStatusFilter(value || null)}
              options={STATUS_OPTIONS as unknown as { value: string; label: string }[]}
              placeholder="Filter by status"
              optionLabelProp="label"
              optionFilterProp="label"
            />
            <Button onClick={() => { void vm.reload(); }} loading={vm.loading} icon={<ReloadOutlined />}>Refresh</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <div className="requests-summary-grid">
        <Card className="requests-summary-card" hoverable size="small">
          <div className="card-label">Total</div>
          <div className="requests-summary-value">{vm.stats.total}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-pending" hoverable size="small">
          <div className="card-label">Need Approval</div>
          <div className="requests-summary-value">{vm.stats.pendingApproval}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-progress" hoverable size="small">
          <div className="card-label">Publishing</div>
          <div className="requests-summary-value">{vm.stats.publishing}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-failed" hoverable size="small">
          <div className="card-label">Failed</div>
          <div className="requests-summary-value">{vm.stats.failed}</div>
        </Card>
        <Card className="requests-summary-card requests-summary-card-success" hoverable size="small">
          <div className="card-label">Published</div>
          <div className="requests-summary-value">{vm.stats.published}</div>
        </Card>
      </div>

      <Card className="requests-table-card">
        <Table
          rowKey="id"
          loading={vm.loading}
          columns={columns}
          dataSource={vm.rows}
          pagination={{ pageSize: 15, showSizeChanger: false }}
          rowClassName={(row) => `requests-row requests-row-${row.status || 'unknown'}`}
          expandable={{
            expandedRowRender: (row) => {
              const errorText = row.lastError || row.jobError;
              const hasPrData = Boolean(row.prUrl || row.prNumber || row.branchName);
              return (
                <div className="requests-expanded">
                  <div className="requests-expanded-grid">
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">Pipeline status</span>
                      <span>{row.jobStatus ? <StatusTag value={row.jobStatus} /> : <Text type="secondary">No job yet</Text>}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">Pipeline step</span>
                      <span className="mono">{row.jobStep || '—'}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">Attempt</span>
                      <span className="mono">{row.attemptNo ?? 0}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">Commit</span>
                      <span className="mono">{row.commitSha || '—'}</span>
                    </div>
                    {hasPrData && (
                      <div className="requests-expanded-item">
                        <span className="requests-expanded-label">Branch</span>
                        <span className="mono" title={row.branchName || ''}>{row.branchName || '—'}</span>
                      </div>
                    )}
                    {hasPrData && (
                      <div className="requests-expanded-item">
                        <span className="requests-expanded-label">Pull request</span>
                        <span>
                          {row.prUrl ? (
                            <a href={row.prUrl} target="_blank" rel="noreferrer">PR #{row.prNumber || 'open'}</a>
                          ) : (
                            <Text type="secondary">No PR</Text>
                          )}
                        </span>
                      </div>
                    )}
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">Created at</span>
                      <span className="mono">{formatTs(row.createdAt)}</span>
                    </div>
                    <div className="requests-expanded-item">
                      <span className="requests-expanded-label">Updated at</span>
                      <span className="mono">{formatTs(row.updatedAt)}</span>
                    </div>
                  </div>

                  {errorText && (
                    <div className="requests-expanded-error">
                      <span className="requests-expanded-label">Last error</span>
                      <Tooltip title={errorText}>
                        <div className="requests-error-text">{String(errorText)}</div>
                      </Tooltip>
                    </div>
                  )}
                </div>
              );
            },
          }}
        />
      </Card>
      <Modal
        title="Reject publication request"
        open={vm.rejectModalOpen}
        onCancel={vm.closeRejectDialog}
        onOk={() => { void vm.confirmReject(); }}
        okText="Reject"
        cancelText="Cancel"
        okButtonProps={{ danger: true, disabled: !vm.rejectTarget }}
      >
        <div className="requests-expanded-reason">
          <span className="requests-expanded-label">Reason</span>
          <Input.TextArea
            autoFocus
            rows={4}
            placeholder="Explain why this publication request is rejected"
            value={vm.rejectReason}
            onChange={(event) => vm.setRejectReason(event.target.value)}
          />
        </div>
      </Modal>
    </div>
  );
}
