/**
 * BenchmarkPage — список кейсов (cases) бенчмарка. 1:1 перенос pages/Benchmark.jsx.
 *
 * UI = render state из useBenchmarkCases + 2 модалки (New Case / Start Run).
 * Логика state-инкапсулирована в хуке; прямые apiRequest здесь НЕТ.
 */

import { useMemo, useState } from 'react';
import {
  Alert,
  Button,
  Card,
  Col,
  Empty,
  Form,
  Grid,
  Input,
  Modal,
  Popconfirm,
  Popover,
  Row,
  Select,
  Space,
  Table,
  Tag,
  Typography,
} from 'antd';
import type { MenuProps } from 'antd';
import {
  DeleteOutlined,
  PlayCircleOutlined,
  PlusOutlined,
  ReloadOutlined,
  SearchOutlined,
} from '@ant-design/icons';
import { useNavigate } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { formatDate, message, StatusTag } from '@shared/index';

const RUNS_PREVIEW_LIMIT = 2;

// antd Menu/Dropdown items — кастуем при TS-ошибках.
export type BenchmarkMenuItems = MenuProps['items'];
import { benchmarkLabPath } from '../../lib';
import {
  useBenchmarkCases,
  normalizeCodingAgent,
} from '../hooks';
import type { BenchCase, BenchRun } from '../hooks';

const { Text, Paragraph } = Typography;
const { useBreakpoint } = Grid;

const CODING_AGENT_OPTIONS = [
  { value: 'qwen', label: 'qwen' },
  { value: 'gigacode', label: 'gigacode' },
  { value: 'claude', label: 'claude' },
  { value: 'codex', label: 'codex' },
  { value: 'opencode', label: 'opencode' },
];

const ARTIFACT_TYPE_OPTIONS = [{ value: 'SKILL', label: 'Skill' }];

function formatStatus(s: string | null | undefined): string {
  return (s || '').replace(/_/g, ' ').replace(/\b\w/g, (c) => c.toUpperCase());
}

function formatWithoutArtifactLabel(
  artifactType: string | null | undefined,
  t: (key: string, options?: Record<string, unknown>) => string,
): string {
  if (artifactType === 'SKILL') return t('benchmark.withoutSkill');
  return t('benchmark.withoutArtifact');
}

function caseDisplayName(bc: BenchCase): string {
  return bc.name || bc.instruction.slice(0, 60);
}

interface StartRunFormValues {
  instruction?: string;
  project_id?: string;
  repo_url?: string;
  coding_agent?: string;
}

interface NewCaseFormValues {
  name?: string;
  instruction?: string;
  project_id?: string;
  artifact_type?: string | null;
  artifact_id?: string | null;
  artifact_id_b?: string | null;
  coding_agent?: string | null;
}

export function BenchmarkPage(): JSX.Element {
  const navigate = useNavigate();
  const { t } = useTranslation();
  const screens = useBreakpoint();
  const benchmark = useBenchmarkCases();
  const {
    projects,
    skills,
    runtimeCodingAgent,
    loading,
    searchText,
    statusFilter,
    sortMode,
    setSearchText,
    setStatusFilter,
    setSortMode,
    sortOptions,
    runsByCaseId,
    latestRunByCaseId,
    rows,
    statusOptions,
    stats,
    load,
    createCase,
    deleteCase,
    startRun,
  } = benchmark;

  // New Case modal
  const [caseModalOpen, setCaseModalOpen] = useState(false);
  const [creating, setCreating] = useState(false);
  const [caseForm] = Form.useForm<NewCaseFormValues>();
  const [artifactType, setArtifactType] = useState<string | null>(null);

  // Start Run modal
  const [runModalOpen, setRunModalOpen] = useState(false);
  const [runModalCase, setRunModalCase] = useState<BenchCase | null>(null);
  const [startingRun, setStartingRun] = useState(false);
  const [runForm] = Form.useForm<StartRunFormValues>();
  const caseFormCodingAgent = Form.useWatch('coding_agent', caseForm);
  const runFormCodingAgent = Form.useWatch('coding_agent', runForm);

  const resolveArtifactCodingAgent = (
    type: string | null | undefined,
    artifactId: string | null | undefined,
  ): string | null => {
    if (!type || !artifactId) return null;
    if (type === 'SKILL') {
      const skill = skills.find(
        (item) => item.skill_id === artifactId || item.canonical_name === artifactId,
      );
      return normalizeCodingAgent(skill?.coding_agent);
    }
    return null;
  };

  const inferCaseCodingAgent = (benchCase: BenchCase): string | null => {
    if (!benchCase?.artifact_type) return null;
    const artifactAgentA = resolveArtifactCodingAgent(
      benchCase.artifact_type,
      benchCase.artifact_id,
    );
    const artifactAgentB = resolveArtifactCodingAgent(
      benchCase.artifact_type,
      benchCase.artifact_id_b,
    );
    return artifactAgentA || artifactAgentB || null;
  };

  const artifactOptions = useMemo(() => {
    const selectedAgent = normalizeCodingAgent(caseFormCodingAgent);
    if (artifactType !== 'SKILL') {
      return [];
    }
    return skills
      .filter((s) => !selectedAgent || normalizeCodingAgent(s.coding_agent) === selectedAgent)
      .map((s) => ({
        value: s.skill_id,
        label: `${s.skill_id}${s.name ? ` — ${s.name}` : ''}${s.coding_agent ? ` [${s.coding_agent}]` : ''}`,
      }));
  }, [artifactType, skills, caseFormCodingAgent]);

  const projectName = (id?: string | null) =>
    projects.find((p) => p.id === id)?.name || id || '';

  const handleCreateCase = async (values: NewCaseFormValues): Promise<void> => {
    setCreating(true);
    try {
      const selectedAgent = normalizeCodingAgent(values.coding_agent);
      await createCase(
        {
          instruction: values.instruction || '',
          project_id: values.project_id || '',
          name: values.name || null,
          artifact_type: values.artifact_type || null,
          artifact_id: values.artifact_id || null,
          artifact_type_b: values.artifact_id_b ? (values.artifact_type || null) : null,
          artifact_id_b: values.artifact_id_b || null,
        },
        selectedAgent,
      );
      setCaseModalOpen(false);
      caseForm.resetFields();
      setArtifactType(null);
    } catch (err) {
      message.errorFrom(err, t('benchmark.failedToCreateCase'));
    } finally {
      setCreating(false);
    }
  };

  const handleDeleteCase = async (caseId: string): Promise<void> => {
    await deleteCase(caseId);
  };

  const openRunModal = (bc: BenchCase): void => {
    setRunModalCase(bc);
    const proj = projects.find((p) => p.id === bc.project_id);
    const primaryRepository = Array.isArray(proj?.repositories) ? proj?.repositories?.[0] : null;
    const inferredCodingAgent = inferCaseCodingAgent(bc);
    runForm.setFieldsValue({
      instruction: bc.instruction,
      project_id: bc.project_id || undefined,
      repo_url: primaryRepository?.repo_url || '',
      coding_agent: inferredCodingAgent || runtimeCodingAgent || undefined,
    });
    setRunModalOpen(true);
  };

  const handleStartRun = async (values: StartRunFormValues): Promise<void> => {
    if (!runModalCase) return;
    setStartingRun(true);
    try {
      const selectedAgent = normalizeCodingAgent(values.coding_agent);
      await startRun(
        {
          case_id: runModalCase.id,
          instruction_override:
            values.instruction !== runModalCase.instruction ? values.instruction || null : null,
          project_id_override:
            values.project_id !== runModalCase.project_id ? values.project_id || null : null,
          coding_agent: selectedAgent,
        },
        selectedAgent,
        runModalCase.id,
      );
      setRunModalOpen(false);
    } catch (err) {
      message.errorFrom(err, t('benchmark.failedToStartRun'));
    } finally {
      setStartingRun(false);
    }
  };

  const rowClassName = (bc: BenchCase): string => {
    const latestStatus = latestRunByCaseId[bc.id]?.status;
    const statusClass = latestStatus
      ? `benchmark-table-row-status-${String(latestStatus).toLowerCase()}`
      : '';
    return ['benchmark-table-row', 'benchmark-table-row--clickable', statusClass]
      .filter(Boolean)
      .join(' ');
  };

  const renderRunChip = (run: BenchRun, bc: BenchCase): JSX.Element => (
    <button
      key={run.id}
      type="button"
      className="benchmark-table-run-chip"
      onClick={(e) => {
        e.stopPropagation();
        navigate(benchmarkLabPath(run.case_id || bc.id));
      }}
    >
      <div className="benchmark-table-run-title">
        {run.artifact_id || run.artifact_type || formatStatus(run.status)}
        {` ${t('benchmark.vs')} `}
        {run.artifact_id_b || formatWithoutArtifactLabel(run.artifact_type, t)}
      </div>
      <div className="benchmark-table-run-meta">
        <StatusTag value={String(run.status || '').toLowerCase()} />
        {run.human_verdict && <Tag>{formatStatus(run.human_verdict)}</Tag>}
      </div>
    </button>
  );

  const renderRunsBlock = (bc: BenchCase): JSX.Element => {
    const caseRuns = runsByCaseId[bc.id] || [];
    if (caseRuns.length === 0) {
      return <Text type="secondary" className="benchmark-table-empty-runs">{t('benchmark.noRuns')}</Text>;
    }
    const previewRuns = caseRuns.slice(0, RUNS_PREVIEW_LIMIT);
    const extraCount = Math.max(0, caseRuns.length - RUNS_PREVIEW_LIMIT);
    return (
      <div className="benchmark-table-runs">
        {previewRuns.map((run) => renderRunChip(run, bc))}
        {extraCount > 0 && (
          <Popover
            trigger="click"
            placement="bottomRight"
            overlayClassName="benchmark-table-runs-popover"
            content={
              <div className="benchmark-table-runs-more-list">
                {caseRuns.slice(RUNS_PREVIEW_LIMIT).map((run) => renderRunChip(run, bc))}
              </div>
            }
          >
            <Button
              size="small"
              className="benchmark-table-runs-more-btn"
              onClick={(e) => e.stopPropagation()}
            >
              {t('benchmark.moreRuns', { count: extraCount })}
            </Button>
          </Popover>
        )}
      </div>
    );
  };

  const renderCaseActions = (bc: BenchCase, compact = false): JSX.Element => (
    <Space size={8} className={compact ? 'benchmark-mobile-actions' : ''} onClick={(e) => e.stopPropagation()}>
      <Button
        className="benchmark-table-action-btn benchmark-table-action-btn-primary"
        icon={<PlayCircleOutlined />}
        onClick={() => openRunModal(bc)}
        disabled={!bc.artifact_type || !bc.artifact_id}
        title={!bc.artifact_type || !bc.artifact_id ? t('benchmark.noArtifactConfigured') : t('benchmark.startRunTooltip')}
      >
        {t('benchmark.runAction')}
      </Button>
      <Popconfirm
        title={t('benchmark.deleteCaseTitle', { name: caseDisplayName(bc) })}
        onConfirm={() => handleDeleteCase(bc.id)}
        okText={t('common.delete')}
        okButtonProps={{ danger: true }}
      >
        <Button
          className="benchmark-table-action-btn benchmark-table-action-btn-danger"
          icon={<DeleteOutlined />}
          danger
        >
          {t('common.delete')}
        </Button>
      </Popconfirm>
    </Space>
  );

  const columns = [
    {
      title: t('benchmark.colCase'),
      key: 'case',
      width: 260,
      render: (_: unknown, bc: BenchCase) => {
        const caseRunsCount = (runsByCaseId[bc.id] || []).length;
        const latestRun = latestRunByCaseId[bc.id];
        return (
          <div className="benchmark-table-case">
            <div className="benchmark-table-case-head">
              <div className="benchmark-table-case-main">{caseDisplayName(bc)}</div>
              <span className="benchmark-table-case-count">{t('benchmark.caseRunsCount', { count: caseRunsCount })}</span>
            </div>
            <div className="benchmark-table-case-meta">
              <span className="benchmark-table-project-chip">{projectName(bc.project_id)}</span>
              <span className="benchmark-table-created-meta">{t('benchmark.createdAgo', { date: formatDate(bc.created_at) })}</span>
              {latestRun?.created_at && (
                <span className="benchmark-table-created-meta">{t('benchmark.lastRunAgo', { date: formatDate(latestRun.created_at) })}</span>
              )}
              {bc.artifact_type && (
                <div className="benchmark-table-artifact-compact">
                  <div className="benchmark-table-artifact-line">
                    <span className="benchmark-table-artifact-label">{t('benchmark.runALabel')}</span>
                    <span className="benchmark-table-artifact-value">{bc.artifact_id}</span>
                  </div>
                  <div className="benchmark-table-artifact-line">
                    <span className="benchmark-table-artifact-label">{t('benchmark.runBLabel')}</span>
                    <span className="benchmark-table-artifact-value">
                      {bc.artifact_id_b || formatWithoutArtifactLabel(bc.artifact_type, t)}
                    </span>
                  </div>
                </div>
              )}
            </div>
          </div>
        );
      },
    },
    {
      title: t('benchmark.colInstruction'),
      key: 'instruction',
      width: 360,
      render: (_: unknown, bc: BenchCase) => (
        <Paragraph className="benchmark-table-instruction" ellipsis={{ rows: 2, tooltip: bc.instruction }}>
          {bc.instruction}
        </Paragraph>
      ),
    },
    {
      title: t('benchmark.colRuns'),
      key: 'runs',
      width: 340,
      render: (_: unknown, bc: BenchCase) => renderRunsBlock(bc),
    },
    {
      title: '',
      key: 'actions',
      width: 188,
      render: (_: unknown, bc: BenchCase) => renderCaseActions(bc),
    },
  ];

  const isDesktopTable = screens.lg;

  return (
    <div className="cards-page gates-inbox-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls gates-inbox-header benchmark-header">
          <Space className="gates-inbox-controls" wrap>
            <Input
              allowClear
              value={searchText}
              onChange={(e) => setSearchText(e.target.value)}
              placeholder={t('benchmark.searchPlaceholder')}
              prefix={<SearchOutlined />}
              style={{ width: 260 }}
            />
            <Select
              allowClear
              placeholder={t('benchmark.runStatusPlaceholder')}
              value={statusFilter}
              onChange={(v) => setStatusFilter(v || null)}
              options={statusOptions}
              style={{ width: 160 }}
            />
            <Select
              value={sortMode}
              onChange={setSortMode}
              options={sortOptions}
              style={{ width: 170 }}
            />
            <Button icon={<ReloadOutlined />} onClick={load} loading={loading}>{t('common.refresh')}</Button>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCaseModalOpen(true)}>
              {t('benchmark.newCase')}
            </Button>
          </Space>
        </div>
      </HeaderActionsPortal>

      <Row gutter={[10, 10]} className="gates-inbox-summary-grid">
        <Col xs={24} sm={12} lg={6}>
          <Card className="gates-inbox-summary-card" hoverable size="small">
            <div className="card-label">{t('benchmark.statCases')}</div>
            <div className="gates-inbox-summary-value">{stats.cases}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-awaiting" hoverable size="small">
            <div className="card-label">{t('benchmark.statRunning')}</div>
            <div className="gates-inbox-summary-value">{stats.running}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-approval" hoverable size="small">
            <div className="card-label">{t('benchmark.statWaitingComparison')}</div>
            <div className="gates-inbox-summary-value">{stats.waiting}</div>
          </Card>
        </Col>
        <Col xs={24} sm={12} lg={6}>
          <Card className="gates-inbox-summary-card gates-inbox-summary-card-input" hoverable size="small">
            <div className="card-label">{t('benchmark.statCompleted')}</div>
            <div className="gates-inbox-summary-value">{stats.completed}</div>
          </Card>
        </Col>
      </Row>

      <Card className="gates-inbox-table-card benchmark-table-card">
        {isDesktopTable ? (
          <Table
            columns={columns}
            dataSource={rows}
            rowKey="id"
            loading={loading}
            pagination={{ pageSize: 15, showSizeChanger: false }}
            tableLayout="fixed"
            scroll={{ x: 900 }}
            locale={{
              emptyText: (
                <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('benchmark.noBenchmarkCases')}>
                  <Button type="primary" icon={<PlusOutlined />} onClick={() => setCaseModalOpen(true)}>
                    {t('benchmark.createCase')}
                  </Button>
                </Empty>
              ),
            }}
            rowClassName={rowClassName}
            onRow={(bc: BenchCase) => ({ onClick: () => navigate(benchmarkLabPath(bc.id)) })}
          />
        ) : (
          <div className="benchmark-mobile-list">
            {rows.length === 0 ? (
              <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('benchmark.noBenchmarkCases')}>
                <Button type="primary" icon={<PlusOutlined />} onClick={() => setCaseModalOpen(true)}>
                  {t('benchmark.createCase')}
                </Button>
              </Empty>
            ) : (
              rows.map((bc) => {
                const latestRun = latestRunByCaseId[bc.id];
                const caseRunsCount = (runsByCaseId[bc.id] || []).length;
                return (
                  <Card
                    key={bc.id}
                    size="small"
                    className={`benchmark-mobile-card ${rowClassName(bc)}`}
                    onClick={() => navigate(benchmarkLabPath(bc.id))}
                  >
                    <div className="benchmark-mobile-head">
                      <div className="benchmark-table-case-main">{caseDisplayName(bc)}</div>
                      <span className="benchmark-table-case-count">{t('benchmark.caseRunsCount', { count: caseRunsCount })}</span>
                    </div>
                    <Paragraph className="benchmark-table-instruction" ellipsis={{ rows: 3, tooltip: bc.instruction }}>
                      {bc.instruction}
                    </Paragraph>
                    <div className="benchmark-table-case-meta">
                      <span className="benchmark-table-project-chip">{projectName(bc.project_id)}</span>
                      <span className="benchmark-table-created-meta">{t('benchmark.createdAgo', { date: formatDate(bc.created_at) })}</span>
                      {latestRun?.created_at && (
                        <span className="benchmark-table-created-meta">{t('benchmark.lastRunAgo', { date: formatDate(latestRun.created_at) })}</span>
                      )}
                    </div>
                    <div className="benchmark-mobile-runs">{renderRunsBlock(bc)}</div>
                    <div className="benchmark-mobile-actions-wrap">{renderCaseActions(bc, true)}</div>
                  </Card>
                );
              })
            )}
          </div>
        )}
      </Card>

      {/* New Case Modal */}
      <Modal
        open={caseModalOpen}
        title={t('benchmark.modalNewCaseTitle')}
        onCancel={() => {
          setCaseModalOpen(false);
          caseForm.resetFields();
          setArtifactType(null);
        }}
        onOk={() => caseForm.submit()}
        okText={t('common.create')}
        cancelText={t('common.cancel')}
        confirmLoading={creating}
        destroyOnHidden
      >
        <Form
          form={caseForm}
          layout="vertical"
          onFinish={handleCreateCase}
          style={{ marginTop: 16 }}
          onValuesChange={(changed: Partial<NewCaseFormValues>) => {
            if (changed.artifact_type !== undefined) {
              setArtifactType(changed.artifact_type || null);
              caseForm.setFieldValue('artifact_id', undefined);
              caseForm.setFieldValue('artifact_id_b', undefined);
            }
            if (changed.coding_agent !== undefined) {
              caseForm.setFieldValue('artifact_id', undefined);
              caseForm.setFieldValue('artifact_id_b', undefined);
            }
          }}
        >
          <Form.Item label={t('benchmark.fieldNameOptional')} name="name">
            <Input placeholder={t('benchmark.placeholderName')} />
          </Form.Item>
          <Form.Item label={t('benchmark.fieldArtifactType')} name="artifact_type">
            <Select
              allowClear
              placeholder={t('benchmark.placeholderSkillOptional')}
              options={ARTIFACT_TYPE_OPTIONS}
            />
          </Form.Item>
          <Form.Item
            label={t('benchmark.fieldCodingAgent')}
            name="coding_agent"
            rules={[
              ({ getFieldValue }) => ({
                validator(_, value) {
                  if (getFieldValue('artifact_type') && !value) {
                    return Promise.reject(new Error(t('benchmark.validationCodingAgentRequired')));
                  }
                  return Promise.resolve();
                },
              }),
            ]}
          >
            <Select allowClear placeholder={t('benchmark.placeholderSelectCodingAgent')} options={CODING_AGENT_OPTIONS} />
          </Form.Item>
          {normalizeCodingAgent(caseFormCodingAgent)
            && runtimeCodingAgent
            && normalizeCodingAgent(caseFormCodingAgent) !== runtimeCodingAgent && (
              <Alert
                showIcon
                type="warning"
                style={{ marginBottom: 16 }}
                message={t('benchmark.codingAgentMismatchCase', {
                  runtime: runtimeCodingAgent,
                  selected: normalizeCodingAgent(caseFormCodingAgent),
                })}
              />
          )}
          {artifactType && (
            <Form.Item label={t('benchmark.fieldSkillA')} name="artifact_id">
              <Select
                showSearch
                placeholder={t('benchmark.placeholderSelectArtifact', { type: artifactType.toLowerCase() })}
                filterOption={(input, opt) =>
                  (opt?.label ?? '').toLowerCase().includes(input.toLowerCase())
                }
                options={artifactOptions}
              />
            </Form.Item>
          )}
          {artifactType && (
            <Form.Item label={t('benchmark.fieldSkillBOptional')} name="artifact_id_b">
              <Select
                allowClear
                showSearch
                placeholder={t('benchmark.placeholderSelectArtifactB', { type: artifactType.toLowerCase() })}
                filterOption={(input, opt) =>
                  (opt?.label ?? '').toLowerCase().includes(input.toLowerCase())
                }
                options={artifactOptions}
              />
            </Form.Item>
          )}
          <Form.Item
            label={t('benchmark.fieldProject')}
            name="project_id"
            rules={[{ required: true, message: t('benchmark.validationProjectRequired') }]}
          >
            <Select
              placeholder={t('benchmark.placeholderSelectProject')}
              options={projects.map((p) => ({ value: p.id, label: p.name || p.id }))}
            />
          </Form.Item>
          <Form.Item
            label={t('benchmark.fieldInstructionTask')}
            name="instruction"
            rules={[{ required: true, message: t('benchmark.validationInstructionRequired') }]}
          >
            <Input.TextArea rows={4} placeholder={t('benchmark.placeholderInstruction')} />
          </Form.Item>
        </Form>
      </Modal>

      {/* Start Run Modal */}
      <Modal
        open={runModalOpen}
        title={
          runModalCase
            ? t('benchmark.modalStartRunTitle', {
                a: runModalCase.artifact_type,
                aId: runModalCase.artifact_id,
                bId: runModalCase.artifact_id_b || formatWithoutArtifactLabel(runModalCase.artifact_type, t),
              })
            : t('benchmark.modalStartRunTitleShort')
        }
        onCancel={() => {
          setRunModalOpen(false);
          runForm.resetFields();
        }}
        footer={null}
        destroyOnHidden
      >
        <Form form={runForm} layout="vertical" onFinish={handleStartRun} style={{ marginTop: 16 }}>
          <Row gutter={12}>
            <Col xs={24} md={12}>
              <Form.Item
                label={t('benchmark.fieldCodingAgent')}
                name="coding_agent"
                rules={[{ required: true, message: t('benchmark.validationCodingAgentRequiredShort') }]}
              >
                <Select options={CODING_AGENT_OPTIONS} />
              </Form.Item>
            </Col>
            <Col xs={24} md={12}>
              <Form.Item label={t('benchmark.fieldProject')} name="project_id">
                <Select options={projects.map((p) => ({ value: p.id, label: p.name || p.id }))} />
              </Form.Item>
            </Col>
          </Row>
          {normalizeCodingAgent(runFormCodingAgent)
            && runtimeCodingAgent
            && normalizeCodingAgent(runFormCodingAgent) !== runtimeCodingAgent && (
              <Alert
                showIcon
                type="warning"
                style={{ marginBottom: 16 }}
                message={t('benchmark.codingAgentMismatchRun', {
                  runtime: runtimeCodingAgent,
                  selected: normalizeCodingAgent(runFormCodingAgent),
                })}
              />
          )}
          <Form.Item label={t('benchmark.fieldInstruction')} name="instruction">
            <Input.TextArea rows={4} />
          </Form.Item>
          <Form.Item style={{ marginBottom: 0, textAlign: 'right' }}>
            <Space>
              <Button
                onClick={() => {
                  setRunModalOpen(false);
                  runForm.resetFields();
                }}
              >
                {t('common.cancel')}
              </Button>
              <Button type="primary" htmlType="submit" loading={startingRun} icon={<PlayCircleOutlined />}>
                {t('benchmark.runAction')}
              </Button>
            </Space>
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}

