import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { Button, Card, Col, Empty, Input, Row, Select, Space, Table, Typography } from 'antd';
import { ReloadOutlined, SearchOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { StatusTag, usePageNavigation } from '@shared/index';
import { formatDate, normalizeSearch } from '@domains/runtime/lib';
import { useGatesInbox } from '../hooks';
import { getGateDetailPath } from '@shared/lib/runRoutes';

const { Title, Text } = Typography;

/* eslint-disable @typescript-eslint/no-explicit-any */

function normalizeOptional(value: string | null): string | null {
  const normalized = String(value || '').trim();
  return normalized || null;
}

function buildSearchParams({
  searchText,
  statusFilter,
  kindFilter,
  roleFilter,
}: {
  searchText: string;
  statusFilter: string | null;
  kindFilter: string | null;
  roleFilter: string | null;
}): URLSearchParams {
  const params = new URLSearchParams();
  if (searchText?.trim()) {
    params.set('search', searchText.trim());
  }
  if (statusFilter) {
    params.set('status', statusFilter);
  }
  if (kindFilter) {
    params.set('kind', kindFilter);
  }
  if (roleFilter) {
    params.set('role', roleFilter);
  }
  return params;
}

export function GatesInboxPage(): JSX.Element {
  const { t } = useTranslation();
  const navigation = usePageNavigation();
  const [searchParams, setSearchParams] = useSearchParams();
  const initialSearchText = searchParams.get('search') || '';
  const initialStatusFilter = normalizeOptional(searchParams.get('status'));
  const initialKindFilter = normalizeOptional(searchParams.get('kind'));
  const initialRoleFilter = normalizeOptional(searchParams.get('role'));
  const { gates, loading, reload } = useGatesInbox();
  const [searchText, setSearchText] = useState(initialSearchText);
  const [statusFilter, setStatusFilter] = useState<string | null>(initialStatusFilter);
  const [kindFilter, setKindFilter] = useState<string | null>(initialKindFilter);
  const [roleFilter, setRoleFilter] = useState<string | null>(initialRoleFilter);

  useEffect(() => {
    const next = buildSearchParams({ searchText, statusFilter, kindFilter, roleFilter });
    if (next.toString() !== searchParams.toString()) {
      setSearchParams(next, { replace: true });
    }
  }, [kindFilter, roleFilter, searchParams, searchText, setSearchParams, statusFilter]);

  const statusOptions = useMemo(() => {
    const set = new Set(gates.map((item) => item.status).filter(Boolean));
    return Array.from(set).map((value) => ({ value, label: value.replace(/_/g, ' ') }));
  }, [gates]);

  const gateKindOptions = useMemo(() => {
    const set = new Set(gates.map((item) => item.gate_kind).filter(Boolean));
    return Array.from(set).map((value) => ({
      value,
      label: value === 'ai_clarification' ? t('clarification.title') : value.replace(/_/g, ' '),
    }));
  }, [gates, t]);

  const roleOptions = useMemo(() => {
    const set = new Set(gates.map((item) => item.assignee_role).filter(Boolean));
    return Array.from(set).map((value) => ({ value, label: value }));
  }, [gates]);

  const rows = useMemo(() => {
    const query = normalizeSearch(searchText);
    return gates.filter((gate) => {
      if (statusFilter && gate.status !== statusFilter) {
        return false;
      }
      if (kindFilter && gate.gate_kind !== kindFilter) {
        return false;
      }
      if (roleFilter && gate.assignee_role !== roleFilter) {
        return false;
      }
      if (!query) {
        return true;
      }
      const searchable = [
        gate.project_name,
        gate.node_id,
        gate.instruction,
        gate.run_id,
        gate.status,
        gate.assignee_role,
        gate.gate_kind,
        gate.flow_canonical_name,
      ]
        .filter(Boolean)
        .join(' ')
        .toLowerCase();
      return searchable.includes(query);
    });
  }, [gates, kindFilter, roleFilter, searchText, statusFilter]);

  const stats = useMemo(() => {
    const base = rows;
    return {
      total: base.length,
      approvals: base.filter((item) => item.gate_kind === 'human_approval').length,
      inputs: base.filter((item) => item.gate_kind === 'human_input').length,
      awaitingDecision: base.filter((item) => ['awaiting_assignee_decision', 'review_in_progress',
        'awaiting_final_assignee_decision'].includes(item.status)).length,
      awaitingInput: base.filter((item) => item.status === 'awaiting_input').length,
    };
  }, [rows]);

  const columns = [
    {
      title: t('inbox.colQueue'),
      key: 'queue',
      width: 280,
      render: (_: unknown, gate: any): ReactNode => (
        <div className="gates-inbox-project-cell">
          <Link className="gates-inbox-project-main hg-object-link" to={getGateDetailPath(gate, gate.gate_kind === 'human_approval' ? 'gates-inbox' : undefined)} aria-label={gate.project_name || gate.node_id}>{gate.project_name || '—'}</Link>
          <div className="gates-inbox-project-meta">
            <span className="mono">{gate.node_id}</span>
            <span>{gate.flow_canonical_name || t('inbox.flowUnavailable')}</span>
          </div>
        </div>
      ),
    },
    {
      title: t('inbox.colInstruction'),
      dataIndex: 'instruction',
      key: 'instruction',
      width: 320,
      render: (value: string): ReactNode => (
        <Typography.Paragraph
          className="gates-inbox-instruction"
          ellipsis={{ rows: 2, tooltip: value || '—' }}
        >
          {value || '—'}
        </Typography.Paragraph>
      ),
    },
    {
      title: t('inbox.colGate'),
      key: 'gate_kind',
      width: 170,
      render: (_: unknown, gate: any): ReactNode => <StatusTag value={gate.gate_kind || 'unknown'} />,
    },
    {
      title: t('inbox.status'),
      key: 'status',
      width: 170,
      render: (_: unknown, gate: any): ReactNode => <StatusTag value={gate.status} />,
    },
    {
      title: t('runConsole.colRun'),
      dataIndex: 'run_id',
      key: 'run_id',
      width: 180,
      responsive: ['lg' as const],
      render: (value: string): ReactNode => <span className="mono">{value || '—'}</span>,
    },
    {
      title: t('inbox.colOpened'),
      dataIndex: 'opened_at',
      key: 'opened_at',
      width: 160,
      responsive: ['xl' as const],
      render: (value: string): ReactNode => <span className="mono">{formatDate(value)}</span>,
    },
    {
      title: t('inbox.role'),
      dataIndex: 'assignee_role',
      key: 'assignee_role',
      width: 160,
      responsive: ['md' as const],
      render: (value: string): ReactNode => (value || '—'),
    },
  ];

  return (
    <div className="cards-page gates-inbox-page">
      <div className="page-header gates-inbox-header">
        <div className="gates-inbox-title">
          <Title level={3} style={{ margin: 0 }}>{t('route.gatesInbox')}</Title>
          <Text type="secondary">{t('inbox.subtitle')}</Text>
        </div>
      </div>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls gates-inbox-header">
          <Space className="gates-inbox-controls" wrap>
            <Input
              allowClear
              data-testid="gates-inbox-search"
              value={searchText}
              onChange={(event) => setSearchText(event.target.value)}
              placeholder={t('inbox.searchPlaceholder')}
              prefix={<SearchOutlined />}
              style={{ width: 300 }}
            />
            <Select
              allowClear
              placeholder={t('inbox.status')}
              value={statusFilter}
              onChange={(value: string | undefined) => setStatusFilter(value || null)}
              options={statusOptions}
              optionFilterProp="label"
              style={{ width: 170 }}
            />
            <Select
              allowClear
              placeholder={t('inbox.gateType')}
              value={kindFilter}
              onChange={(value: string | undefined) => setKindFilter(value || null)}
              options={gateKindOptions}
              optionFilterProp="label"
              style={{ width: 170 }}
            />
            <Select
              allowClear
              placeholder={t('inbox.role')}
              value={roleFilter}
              onChange={(value: string | undefined) => setRoleFilter(value || null)}
              options={roleOptions}
              optionFilterProp="label"
              style={{ width: 170 }}
            />
            <Button type="default" onClick={() => void reload()} loading={loading} icon={<ReloadOutlined />}>{t('common.refresh')}</Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <Row gutter={[10, 10]} className="gates-inbox-summary-grid">
        <Col xs={24} sm={12} lg={5}>
          <Card className="gates-inbox-summary-card" hoverable size="small">
            <div className="card-label">{t('inbox.total')}</div>
            <div className="gates-inbox-summary-value">{stats.total}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={5}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-approval" hoverable size="small">
            <div className="card-label">{t('inbox.approvalGates')}</div>
            <div className="gates-inbox-summary-value">{stats.approvals}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={5}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-input" hoverable size="small">
            <div className="card-label">{t('inbox.inputGates')}</div>
            <div className="gates-inbox-summary-value">{stats.inputs}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={5}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-awaiting" hoverable size="small">
            <div className="card-label">{t('inbox.awaitingDecision')}</div>
            <div className="gates-inbox-summary-value">{stats.awaitingDecision}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={4}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-awaiting" hoverable size="small">
            <div className="card-label">{t('inbox.awaitingInput')}</div>
            <div className="gates-inbox-summary-value">{stats.awaitingInput}</div>
          </Card>
        </Col>
      </Row>

      <Card className="gates-inbox-table-card">
        <Table
          columns={columns}
          dataSource={rows}
          pagination={{ pageSize: 15, showSizeChanger: false }}
          rowKey="gate_id"
          loading={loading}
          tableLayout="fixed"
          scroll={{ x: 1440 }}
          locale={{ emptyText: <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('inbox.noGatesMatch')} /> }}
          rowClassName={(record: any) => `gates-inbox-row gates-inbox-row-${record.gate_kind || 'unknown'}`}
          onRow={(record: any) => ({
            ...navigation(getGateDetailPath(record, record.gate_kind === 'human_approval' ? 'gates-inbox' : undefined)),
            'data-testid': 'gates-inbox-row',
            'data-gate-id': record.gate_id,
            style: { cursor: 'pointer' },
          })}
        />
      </Card>
    </div>
  );
}

export default GatesInboxPage;
