/** Форма запуска draft Flow внутри Debug; modal-режим оставлен для совместимости. */

import type { FormInstance } from 'antd';
import { Alert, Button, Form, Input, Modal, Select, Tag, Typography } from 'antd';
import { BugOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import {
  ExternalGateSection,
  UserFilesUploadControl,
  userFilesValidator,
  type ExternalGatePreflightNode,
  type RunModelPreflightResponse,
} from '@domains/runtime/run-launch';
import type { DebugLaunchFormValues, FlowDebugLaunchBlock, RunDraftRepoSelection } from '../hooks/useFlowDebugger';

export interface RunDraftModalProps {
  open: boolean;
  starting: boolean;
  runDraftForm: FormInstance<DebugLaunchFormValues>;
  runDraftRequiredEnvVars: string[];
  /** Проект выбирается в модалке (паритет со страницей запуска). */
  projects: Array<{
    id: string;
    name?: string;
    repositories?: Array<{
      alias?: string;
      default_branch?: string;
    }> | null;
  }>;
  selectedProjectId: string | null;
  onSelectedProjectIdChange: (id: string | null) => void;
  /** Жёсткая причина блока (ключ i18n + интерполяция) — алерт в модалке, гейтит OK. */
  launchBlock: FlowDebugLaunchBlock | null;
  /** Мягкая готовность репо-выбора (нет проекта/пустой выбор/маппинг) — гейтит OK. */
  reposReady: boolean;
  /** Репо-секция: null — проект одноколоночный, секция не рендерится. */
  repoSelection?: RunDraftRepoSelection | null;
  draftLabel?: string;
  modelPreflight?: RunModelPreflightResponse | null;
  modelLoading?: boolean;
  modelError?: string | null;
  onRetryModelPreflight?: () => void;
  externalGateNodes?: ExternalGatePreflightNode[];
  externalGateLoading?: boolean;
  externalGateError?: string | null;
  onRetryExternalGatePreflight?: () => void;
  preflightReady?: boolean;
  onOk: () => void;
  onCancel: () => void;
}

function repoSelectOptions(aliases: string[]): Array<{ value: string; label: string }> {
  return aliases.map((alias) => ({ value: alias, label: alias }));
}

function RepoSelectionCard({ repoSelection }: { repoSelection: RunDraftRepoSelection }): JSX.Element {
  const { t } = useTranslation();
  const selected = repoSelection.selectedRepositoryAliases;
  // Сводка «репозиторий → псевдоним сценария»; маппинг можно изменить ниже.
  const flowAliasByRepo = new Map(
    Object.entries(repoSelection.effectiveMapping).map(([flowAlias, repo]) => [repo, flowAlias]),
  );
  const mappingSummary = selected
    .map((repo) => `${repo} → ${flowAliasByRepo.get(repo) ?? t('runLaunch.contextOnly')}`)
    .join(' · ');

  return (
    <div data-testid={TESTIDS.flowDebug.runDraftRepoCard}>
      <Form.Item
        label={t('flowDebug.phSelectRepositories')}
        validateStatus={selected.length === 0 ? 'error' : undefined}
        help={selected.length === 0 ? t('flowDebug.hintNoProjectRepositoriesSelected') : undefined}
        style={{ marginBottom: repoSelection.draftIsMultirepository ? 8 : 0 }}
      >
        <Select
          mode="multiple"
          data-testid={TESTIDS.flowDebug.runDraftRepoSelect}
          placeholder={t('flowDebug.phSelectRepositories')}
          value={selected}
          options={repoSelectOptions(repoSelection.projectRepositoryAliases)}
          onChange={repoSelection.onSelectedRepositoryAliasesChange}
        />
      </Form.Item>
      {repoSelection.draftIsMultirepository && (
        <>
          {repoSelection.draftFlowAliases.map((alias) => (
            <Form.Item key={alias} label={`${alias} →`} style={{ marginBottom: 8 }}>
              <Select
                value={repoSelection.effectiveMapping[alias]}
                options={repoSelectOptions(selected)}
                onChange={(projectAlias) => repoSelection.onMappingChange?.(alias, projectAlias)}
              />
            </Form.Item>
          ))}
          <Typography.Text
            type="secondary"
            data-testid={TESTIDS.flowDebug.runDraftMappingSummary}
            style={{
              display: 'block',
              marginBottom: repoSelection.missingFlowAliases.length > 0 ? 4 : 0,
            }}
          >
            {mappingSummary}
          </Typography.Text>
          {repoSelection.missingFlowAliases.length > 0 && (
            <Typography.Text type="danger" data-testid={TESTIDS.flowDebug.runDraftMappingError}>
              {t('flowDebug.errorMappingIncomplete', {
                aliases: repoSelection.missingFlowAliases.join(', '),
              })}
            </Typography.Text>
          )}
        </>
      )}
    </div>
  );
}

export function RunDraftModal({
  open,
  starting,
  runDraftForm,
  runDraftRequiredEnvVars,
  projects,
  selectedProjectId,
  onSelectedProjectIdChange,
  launchBlock,
  reposReady,
  repoSelection,
  draftLabel,
  modelPreflight,
  modelLoading = false,
  modelError,
  onRetryModelPreflight,
  externalGateNodes = [],
  externalGateLoading = false,
  externalGateError,
  onRetryExternalGatePreflight,
  preflightReady = true,
  onOk,
  onCancel,
}: RunDraftModalProps): JSX.Element {
  const { t } = useTranslation();
  const project = projects.find((item) => item.id === selectedProjectId);
  const repositories = (project?.repositories || []).filter((item) => item.alias);
  const selectedAliases = repoSelection?.selectedRepositoryAliases || repositories.map((item) => item.alias || '');
  const featureRequest = Form.useWatch('feature_request', runDraftForm) as string | undefined;
  const envValues = Form.useWatch('env', runDraftForm) as Record<string, string> | undefined;
  const selectedRunModel = Form.useWatch('run_model', runDraftForm) as string | undefined;
  const missingEnv = runDraftRequiredEnvVars.filter((key) => !String(envValues?.[key] || '').trim());
  const canLaunch =
    reposReady &&
    !launchBlock &&
    preflightReady &&
    Boolean(featureRequest?.trim()) &&
    missingEnv.length === 0 &&
    (!modelPreflight?.available_models.length || Boolean(selectedRunModel));
  const content = (
    <Form form={runDraftForm} layout="vertical" className="debug-launch-form">
      <div className="debug-launch-context">
        <div>
          <div className="debug-launch-context-label">{t('flowDebug.launchContext')}</div>
          <div className="debug-launch-context-name">{draftLabel || t('flowDebug.runDraft')}</div>
        </div>
        <div className="debug-launch-context-tags">
          <Tag color="blue">local</Tag>
          <Tag>debug/&lt;runId&gt;</Tag>
        </div>
      </div>
      <div className="debug-launch-grid">
        <div className="debug-launch-column">
          <section className="debug-launch-section">
            <h3>{t('runLaunch.userTaskSectionTitle')}</h3>
            <Form.Item label={t('runLaunch.fieldProject')}>
              <Select
                showSearch
                optionFilterProp="label"
                data-testid={TESTIDS.flowDebug.projectSelect}
                placeholder={t('flowDebug.phSelectProject')}
                value={selectedProjectId || undefined}
                options={projects.map((project) => ({
                  value: project.id,
                  label: project.name,
                }))}
                onChange={onSelectedProjectIdChange}
              />
            </Form.Item>
            {launchBlock && (
              <Alert
                type="warning"
                showIcon
                data-testid={TESTIDS.flowDebug.runDraftLaunchBlock}
                message={t(launchBlock.key, launchBlock.values)}
                style={{ marginBottom: 12 }}
              />
            )}
            <Form.Item
              label={t('flowDebug.fieldFeatureRequest')}
              htmlFor="debug-launch-feature-request"
              required
              className="run-launch-request-composer-item"
            >
              <div className="run-launch-request-composer">
                <Form.Item
                  name="feature_request"
                  noStyle
                  rules={[
                    {
                      required: true,
                      whitespace: true,
                      message: t('flowDebug.ruleDescribeFeatureRequest'),
                    },
                  ]}
                >
                  <Input.TextArea
                    id="debug-launch-feature-request"
                    rows={5}
                    data-testid={TESTIDS.flowDebug.runDraftFeatureRequest}
                    placeholder={t('flowDebug.phFeatureRequest')}
                  />
                </Form.Item>
                <Form.Item
                  name="user_files"
                  noStyle
                  valuePropName="fileList"
                  getValueFromEvent={(event: { fileList?: unknown[] }) => event?.fileList || []}
                  rules={[userFilesValidator(t)]}
                >
                  <UserFilesUploadControl />
                </Form.Item>
              </div>
            </Form.Item>
          </section>
          <section className="debug-launch-section">
            <h3>{t('flowDebug.cardTitleRepositories')}</h3>
            {!repoSelection && selectedAliases.length === 1 && <Tag>{selectedAliases[0]}</Tag>}
            {repoSelection && <RepoSelectionCard repoSelection={repoSelection} />}
            {repoSelection && !repoSelection.draftIsMultirepository && selectedAliases.length > 1 && (
              <Form.Item name="flow_repository_alias" label={t('runLaunch.artifactsRepositoryLabel')}>
                <Select options={repoSelectOptions(selectedAliases)} placeholder={selectedAliases[0]} />
              </Form.Item>
            )}
            {repositories
              .filter((repo) => selectedAliases.includes(repo.alias || ''))
              .map((repo) => (
                <Form.Item
                  key={repo.alias}
                  name={['repository_branch_overrides', repo.alias || '']}
                  label={t('runLaunch.checkoutBranchOverride', {
                    alias: repo.alias,
                  })}
                >
                  <Input placeholder={repo.default_branch || 'main'} />
                </Form.Item>
              ))}
          </section>
        </div>
        <div className="debug-launch-column">
          <section className="debug-launch-section">
            <h3>{t('flowDebug.launchExecutionSection')}</h3>
            <Form.Item name="gate_mode" label={t('runLaunch.fieldGateMode')} initialValue="require_all_gates">
              <Select
                options={[
                  {
                    value: 'require_all_gates',
                    label: t('runLaunch.gateModeRequireAll'),
                  },
                  {
                    value: 'skip_all_gates',
                    label: t('runLaunch.gateModeSkipAll'),
                  },
                  {
                    value: 'require_po_gates_only',
                    label: t('runLaunch.gateModeRequirePoOnly'),
                  },
                ]}
              />
            </Form.Item>
            {modelError && (
              <Alert
                type="error"
                showIcon
                message={t('runLaunch.modelsUnavailable')}
                description={modelError}
                action={
                  onRetryModelPreflight && (
                    <Button size="small" onClick={onRetryModelPreflight}>
                      {t('common.retry')}
                    </Button>
                  )
                }
              />
            )}
            {modelLoading && <Typography.Text type="secondary">{t('runLaunch.modelsLoading')}</Typography.Text>}
            {modelPreflight && modelPreflight.available_models.length > 0 && (
              <Form.Item
                name="run_model"
                label={t('runLaunch.fieldRunModel')}
                rules={[
                  {
                    required: true,
                    message: t('runLaunch.validationSelectRunModel'),
                  },
                ]}
              >
                <Select
                  options={modelPreflight.available_models.map((model) => ({
                    value: model.model_id,
                    label: model.name ? `${model.name} (${model.model_id})` : model.model_id,
                  }))}
                />
              </Form.Item>
            )}
            {(modelPreflight?.unavailable_model_nodes.length || 0) > 0 && (
              <Alert
                type="warning"
                showIcon
                message={t('runLaunch.modelsUnavailableNodes', {
                  count: modelPreflight?.unavailable_model_nodes.length,
                })}
                style={{ marginBottom: 12 }}
              />
            )}
            {externalGateError && (
              <Alert
                type="error"
                showIcon
                message={externalGateError}
                action={
                  onRetryExternalGatePreflight && (
                    <Button size="small" onClick={onRetryExternalGatePreflight}>
                      {t('common.retry')}
                    </Button>
                  )
                }
              />
            )}
            {externalGateLoading && externalGateNodes.length === 0 && (
              <Typography.Text type="secondary">{t('runLaunch.externalGateLoading')}</Typography.Text>
            )}
            <ExternalGateSection nodes={externalGateNodes} loading={externalGateLoading} />
          </section>
          {runDraftRequiredEnvVars.length > 0 && (
            <section className="debug-launch-section">
              <h3>{t('flowDebug.cardTitleEnvVars')}</h3>
              <Typography.Text type="secondary">{t('flowDebug.launchEnvHint')}</Typography.Text>
              {runDraftRequiredEnvVars.map((key) => (
                <Form.Item
                  key={key}
                  label={`env.${key}`}
                  name={['env', key]}
                  rules={[
                    {
                      required: true,
                      whitespace: true,
                      message: t('flowDebug.ruleEnvValue', { key }),
                    },
                  ]}
                >
                  <Input.Password autoComplete="off" />
                </Form.Item>
              ))}
              {missingEnv.length > 0 && (
                <Typography.Text type="warning">
                  {t('flowDebug.missingLaunchEnv', {
                    names: missingEnv.join(', '),
                  })}
                </Typography.Text>
              )}
            </section>
          )}
          <div className="debug-launch-publication-note">
            <Tag color="blue">local</Tag>
            <Typography.Text type="secondary">{t('flowDebug.launchLocalHint')}</Typography.Text>
          </div>
        </div>
      </div>
    </Form>
  );
  return (
    <Modal
      title={
        <span className="debug-launch-title">
          <BugOutlined /> {t('flowDebug.runDraft')}
        </span>
      }
      open={open}
      okText={t('flowDebug.runDraft')}
      cancelText={t('common.cancel')}
      okButtonProps={{
        'data-testid': TESTIDS.flowDebug.runDraftConfirm,
        disabled: !canLaunch,
      }}
      confirmLoading={starting}
      onOk={onOk}
      onCancel={onCancel}
      maskClosable={!starting}
      keyboard={!starting}
      className="debug-launch-modal"
      width={1000}
    >
      {content}
    </Modal>
  );
}
