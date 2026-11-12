/** Форма запуска draft Flow внутри Debug; modal-режим оставлен для совместимости. */

import type { FormInstance } from 'antd';
import { Alert, Button, Form, Input, Modal, Select, Typography } from 'antd';
import { BugOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useEffect, useState } from 'react';
import { TESTIDS } from '@shared/index';
import { envVariableDescription, envVariableLabel, type EnvField } from '@shared/lib/envVariables';
import {
  ExternalGateSection,
  McpPreflightSection,
  UserFilesUploadControl,
  userFilesValidator,
  type ExternalGatePreflightNode,
  type RunModelPreflightResponse,
  type UseMcpPreflightResult,
} from '@domains/runtime/run-launch';
import type { DebugLaunchFormValues, FlowDebugLaunchBlock, RunDraftRepoSelection } from '../hooks/useFlowDebugger';

export interface RunDraftModalProps {
  open: boolean;
  starting: boolean;
  runDraftForm: FormInstance<DebugLaunchFormValues>;
  runDraftRequiredEnvVars: string[];
  runDraftEnvFields?: EnvField[];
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
  /** Выбор репозиториев: null — у проекта один репозиторий, показываем его без селекта. */
  repoSelection?: RunDraftRepoSelection | null;
  flowName?: string;
  draftVersion?: string;
  publicationStatus?: string;
  modelPreflight?: RunModelPreflightResponse | null;
  mcpPreflight?: UseMcpPreflightResult;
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

function RepoSelectionFields({ repoSelection }: { repoSelection: RunDraftRepoSelection }): JSX.Element {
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
    <div className="debug-launch-repositories" data-testid={TESTIDS.flowDebug.runDraftRepoCard}>
      <Form.Item
        label={t('runLaunch.repositoriesToUse')}
        validateStatus={selected.length === 0 ? 'error' : undefined}
        help={selected.length === 0 ? t('flowDebug.hintNoProjectRepositoriesSelected') : undefined}
      >
        <Select
          mode="multiple"
          aria-label={t('runLaunch.repositoriesToUse')}
          data-testid={TESTIDS.flowDebug.runDraftRepoSelect}
          placeholder={t('flowDebug.phSelectRepositories')}
          value={selected}
          options={repoSelectOptions(repoSelection.projectRepositoryAliases)}
          onChange={repoSelection.onSelectedRepositoryAliasesChange}
        />
      </Form.Item>
      {repoSelection.draftIsMultirepository && (
        <div className="debug-launch-mapping">
          <Typography.Text type="secondary">{t('flowDebug.launchRepositoryMappingHint')}</Typography.Text>
          {repoSelection.draftFlowAliases.map((alias) => (
            <div className="debug-launch-mapping-row" key={alias}>
              <span className="debug-launch-mapping-alias">{alias}</span>
              <span aria-hidden="true">→</span>
              <Select
                aria-label={t('flowDebug.launchMappingTarget', { alias })}
                value={repoSelection.effectiveMapping[alias]}
                options={repoSelectOptions(selected)}
                onChange={(projectAlias) => repoSelection.onMappingChange?.(alias, projectAlias)}
              />
            </div>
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
        </div>
      )}
    </div>
  );
}

export function RunDraftModal({
  open,
  starting,
  runDraftForm,
  runDraftRequiredEnvVars,
  runDraftEnvFields,
  projects,
  selectedProjectId,
  onSelectedProjectIdChange,
  launchBlock,
  reposReady,
  repoSelection,
  flowName,
  draftVersion,
  publicationStatus,
  modelPreflight,
  mcpPreflight,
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
  const [branchOverridesOpen, setBranchOverridesOpen] = useState(false);
  useEffect(() => {
    if (!open) setBranchOverridesOpen(false);
  }, [open]);
  const project = projects.find((item) => item.id === selectedProjectId);
  const repositories = (project?.repositories || []).filter((item) => item.alias);
  const selectedAliases = repoSelection?.selectedRepositoryAliases || repositories.map((item) => item.alias || '');
  const showArtifactsRepository = Boolean(repoSelection && !repoSelection.draftIsMultirepository && selectedAliases.length > 1);
  const publicationLabel = publicationStatus && !['none', 'draft'].includes(publicationStatus.toLowerCase())
    ? t(`flowDebug.launchPublication.${publicationStatus.toLowerCase()}`, { defaultValue: publicationStatus })
    : t('flowDebug.launchPublication.none');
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
        <div className="debug-launch-context-heading">{t('flowDebug.launchContext')}</div>
        <div className="debug-launch-context-grid">
          <div className="debug-launch-context-item">
            <span>{t('flowDebug.launchFlowLabel')}</span>
            <strong>{flowName || '—'}</strong>
          </div>
          <div className="debug-launch-context-item">
            <span>{t('flowDebug.launchVersionLabel')}</span>
            <strong>{draftVersion ? `v${draftVersion}` : '—'}</strong>
          </div>
          <div className="debug-launch-context-item">
            <span>{t('flowDebug.launchPublicationLabel')}</span>
            <strong>{publicationLabel}</strong>
          </div>
          <div className="debug-launch-context-item">
            <span>{t('flowDebug.launchResultLabel')}</span>
            <strong>{t('flowDebug.launchResultLocal')}</strong>
          </div>
        </div>
        <Typography.Text type="secondary" className="debug-launch-context-hint">{t('flowDebug.launchLocalHint')}</Typography.Text>
      </div>
      <section className="debug-launch-section">
        <h3>{t('runLaunch.userTaskSectionTitle')}</h3>
        <Form.Item
          label={t('runLaunch.fieldFeatureRequest')}
          htmlFor="debug-launch-feature-request"
          required
          className="run-launch-request-composer-item"
        >
          <div className="run-launch-request-composer">
            <Form.Item
              name="feature_request"
              noStyle
              rules={[{ required: true, whitespace: true, message: t('flowDebug.ruleDescribeFeatureRequest') }]}
            >
              <Input.TextArea
                id="debug-launch-feature-request"
                rows={4}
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
        <h3>{t('flowDebug.launchProjectSection')}</h3>
        <div className="run-launch-project-row debug-launch-project-row">
          <Form.Item label={t('runLaunch.fieldProject')} required>
            <Select
              showSearch
              optionFilterProp="label"
              aria-label={t('runLaunch.fieldProject')}
              data-testid={TESTIDS.flowDebug.projectSelect}
              placeholder={t('flowDebug.phSelectProject')}
              value={selectedProjectId || undefined}
              options={projects.map((item) => ({ value: item.id, label: item.name }))}
              onChange={(id) => {
                setBranchOverridesOpen(false);
                onSelectedProjectIdChange(id);
              }}
            />
          </Form.Item>
          {repositories.length > 0 && (
            <Button
              type="text"
              className="run-launch-branch-overrides-trigger"
              aria-expanded={branchOverridesOpen}
              onClick={() => setBranchOverridesOpen((value) => !value)}
            >
              {t('runLaunch.branchOverrides')}
            </Button>
          )}
        </div>
        {launchBlock && (
          <Alert
            type="warning"
            showIcon
            data-testid={TESTIDS.flowDebug.runDraftLaunchBlock}
            message={t(launchBlock.key, launchBlock.values)}
          />
        )}
        {selectedProjectId && mcpPreflight && <McpPreflightSection preflight={mcpPreflight} />}
        {repositories.length > 0 && branchOverridesOpen && (
          <div className="run-launch-branch-overrides-fields">
            {repositories.map((repo) => (
              <Form.Item
                key={repo.alias}
                name={['repository_branch_overrides', repo.alias || '']}
                label={t('runLaunch.checkoutBranchOverride', { alias: repo.alias })}
                className="run-launch-repository-branch-override"
              >
                <Input placeholder={repo.default_branch || 'main'} />
              </Form.Item>
            ))}
          </div>
        )}
        {selectedProjectId && (repositories.length > 0 || repoSelection) && (
          <div className={`debug-launch-repository-select${showArtifactsRepository ? ' debug-launch-repository-select--split' : ''}`}>
            {!repoSelection && selectedAliases.length === 1 && (
              <Form.Item label={t('runLaunch.repositoriesToUse')}>
                <Select
                  aria-label={t('runLaunch.repositoriesToUse')}
                  value={selectedAliases[0]}
                  options={repoSelectOptions(selectedAliases)}
                  disabled
                />
              </Form.Item>
            )}
            {repoSelection && <RepoSelectionFields repoSelection={repoSelection} />}
            {showArtifactsRepository && (
              <Form.Item name="flow_repository_alias" label={t('runLaunch.artifactsRepositoryLabel')}>
                <Select options={repoSelectOptions(selectedAliases)} placeholder={selectedAliases[0]} />
              </Form.Item>
            )}
          </div>
        )}
      </section>

      <section className="debug-launch-section">
        <h3>{t('flowDebug.launchExecutionSection')}</h3>
        <div className="debug-launch-settings-grid">
          <Form.Item name="gate_mode" label={t('runLaunch.fieldGateMode')} initialValue="require_all_gates">
            <Select
              options={[
                { value: 'require_all_gates', label: t('runLaunch.gateModeRequireAll') },
                { value: 'skip_all_gates', label: t('runLaunch.gateModeSkipAll') },
                { value: 'require_po_gates_only', label: t('runLaunch.gateModeRequirePoOnly') },
              ]}
            />
          </Form.Item>
          {modelPreflight && modelPreflight.available_models.length > 0 && (
            <Form.Item
              name="run_model"
              label={t('runLaunch.fieldRunModel')}
              rules={[{ required: true, message: t('runLaunch.validationSelectRunModel') }]}
            >
              <Select
                options={modelPreflight.available_models.map((model) => ({
                  value: model.model_id,
                  label: model.name ? `${model.name} (${model.model_id})` : model.model_id,
                }))}
              />
            </Form.Item>
          )}
        </div>
        {modelError && (
          <Alert
            type="error"
            showIcon
            message={t('runLaunch.modelsUnavailable')}
            description={modelError}
            action={onRetryModelPreflight && <Button size="small" onClick={onRetryModelPreflight}>{t('common.retry')}</Button>}
          />
        )}
        {modelLoading && <Typography.Text type="secondary">{t('runLaunch.modelsLoading')}</Typography.Text>}
        {(modelPreflight?.unavailable_model_nodes.length || 0) > 0 && (
          <Alert
            type="warning"
            showIcon
            message={t('runLaunch.modelsUnavailableNodes', { count: modelPreflight?.unavailable_model_nodes.length })}
          />
        )}
        {externalGateError && (
          <Alert
            type="error"
            showIcon
            message={externalGateError}
            action={onRetryExternalGatePreflight && (
              <Button size="small" onClick={onRetryExternalGatePreflight}>{t('common.retry')}</Button>
            )}
          />
        )}
        {externalGateLoading && externalGateNodes.length === 0 && (
          <Typography.Text type="secondary">{t('runLaunch.externalGateLoading')}</Typography.Text>
        )}
        <ExternalGateSection nodes={externalGateNodes} loading={externalGateLoading}
          existingEnvKeys={runDraftRequiredEnvVars} envFields={runDraftEnvFields} />
        {runDraftRequiredEnvVars.length > 0 && (
          <div className="debug-launch-subsection">
            <h4>{t('flowDebug.cardTitleEnvVars')}</h4>
            <Typography.Text type="secondary">{t('flowDebug.launchEnvHint')}</Typography.Text>
            <div className="debug-launch-env-fields">
              {runDraftRequiredEnvVars.map((key) => (
                <Form.Item
                  key={key}
                  label={envVariableLabel(runDraftEnvFields, key)}
                  extra={envVariableDescription(runDraftEnvFields, key)}
                  name={['env', key]}
                  rules={[{ required: true, whitespace: true, message: t('flowDebug.ruleEnvValue', { key }) }]}
                >
                  <Input />
                </Form.Item>
              ))}
            </div>
            {missingEnv.length > 0 && (
              <Typography.Text type="warning">
                {t('flowDebug.missingLaunchEnv', { names: missingEnv.join(', ') })}
              </Typography.Text>
            )}
          </div>
        )}
      </section>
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
      okText={t('flowDebug.launchButton')}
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
      width={720}
    >
      {content}
    </Modal>
  );
}
