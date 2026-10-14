/**
 * RunDraftModal — модалка "Run Draft".
 *
 * Форма запуска debug-run как на странице запуска: проект выбирается здесь же
 * (селект с поиском), feature_request / env-переменные из YAML draft'а и для
 * мультирепо-проекта — репо-секция: просто выбор репозиториев. Соответствие репо ↔
 * псевдоним сценария не настраивается — оно вычисляется автоматически (identity +
 * первый свободный) и показывается сводкой текстом; flow_repository_alias — скрытый
 * автодефолт «первый выбранный» (useFlowDebugger). Жёсткие блоки (нет репо у проекта,
 * мультирепо-драфт в одноколоночном проекте и т.п.) — алертом, OK гейтится ими и
 * мягкой готовностью репо-выбора. Состояние живёт в useFlowDebugger (переживает close),
 * модалка чисто презентационная. publish_mode и work_branch не вводятся: debug-run
 * всегда идёт publish_mode=branch, ветку debug/<runId> назначает сервер.
 */

import type { FormInstance } from 'antd';
import { Alert, Card, Form, Input, Modal, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { FlowDebugLaunchBlock, RunDraftRepoSelection } from '../hooks/useFlowDebugger';

export interface RunDraftModalProps {
  open: boolean;
  starting: boolean;
  runDraftForm: FormInstance<{
    feature_request: string;
    env: Record<string, string>;
  }>;
  runDraftRequiredEnvVars: string[];
  /** Проект выбирается в модалке (паритет со страницей запуска). */
  projects: Array<{ id: string; name?: string }>;
  selectedProjectId: string | null;
  onSelectedProjectIdChange: (id: string | null) => void;
  /** Жёсткая причина блока (ключ i18n + интерполяция) — алерт в модалке, гейтит OK. */
  launchBlock: FlowDebugLaunchBlock | null;
  /** Мягкая готовность репо-выбора (нет проекта/пустой выбор/маппинг) — гейтит OK. */
  reposReady: boolean;
  /** Репо-секция: null — проект одноколоночный, секция не рендерится. */
  repoSelection?: RunDraftRepoSelection | null;
  onOk: () => void;
  onCancel: () => void;
}

function repoSelectOptions(aliases: string[]): Array<{ value: string; label: string }> {
  return aliases.map((alias) => ({ value: alias, label: alias }));
}

function RepoSelectionCard({ repoSelection }: { repoSelection: RunDraftRepoSelection }): JSX.Element {
  const { t } = useTranslation();
  const selected = repoSelection.selectedRepositoryAliases;
  // Сводка «репозиторий → псевдоним сценария» (паритет со summary страницы запуска):
  // соответствие вычисляется автоматически (identity + первый свободный), репо без
  // таргета — «только контекст». Никаких настраиваемых полей маппинга.
  const flowAliasByRepo = new Map(
    Object.entries(repoSelection.effectiveMapping).map(([flowAlias, repo]) => [repo, flowAlias]),
  );
  const mappingSummary = selected
    .map((repo) => `${repo} → ${flowAliasByRepo.get(repo) ?? t('runLaunch.contextOnly')}`)
    .join(' · ');

  return (
    <Card size="small" title={t('flowDebug.cardTitleRepositories')} style={{ marginBottom: 8 }} data-testid={TESTIDS.flowDebug.runDraftRepoCard}>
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
          <Typography.Text
            type="secondary"
            data-testid={TESTIDS.flowDebug.runDraftMappingSummary}
            style={{ display: 'block', marginBottom: repoSelection.missingFlowAliases.length > 0 ? 4 : 0 }}
          >
            {mappingSummary}
          </Typography.Text>
          {repoSelection.missingFlowAliases.length > 0 && (
            <Typography.Text type="danger" data-testid={TESTIDS.flowDebug.runDraftMappingError}>
              {t('flowDebug.errorMappingIncomplete', { aliases: repoSelection.missingFlowAliases.join(', ') })}
            </Typography.Text>
          )}
        </>
      )}
    </Card>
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
  onOk,
  onCancel,
}: RunDraftModalProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <Modal
      title={t('flowDebug.runDraft')}
      open={open}
      okText={t('flowDebug.runDraft')}
      cancelText={t('common.cancel')}
      okButtonProps={{
        'data-testid': TESTIDS.flowDebug.runDraftConfirm,
        disabled: !reposReady || !!launchBlock,
      }}
      confirmLoading={starting}
      onOk={onOk}
      onCancel={onCancel}
      destroyOnHidden
    >
      <Form form={runDraftForm} layout="vertical">
        <Form.Item label={t('runLaunch.fieldProject')}>
          <Select
            showSearch
            optionFilterProp="label"
            data-testid={TESTIDS.flowDebug.projectSelect}
            placeholder={t('flowDebug.phSelectProject')}
            value={selectedProjectId || undefined}
            options={projects.map((project) => ({ value: project.id, label: project.name }))}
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
          name="feature_request"
          rules={[{ required: true, whitespace: true, message: t('flowDebug.ruleDescribeFeatureRequest') }]}
        >
          <Input.TextArea
            rows={6}
            data-testid={TESTIDS.flowDebug.runDraftFeatureRequest}
            placeholder={t('flowDebug.phFeatureRequest')}
          />
        </Form.Item>
        {repoSelection && <RepoSelectionCard repoSelection={repoSelection} />}
        {runDraftRequiredEnvVars.length > 0 && (
          <Card size="small" title={t('flowDebug.cardTitleEnvVars')} style={{ marginBottom: 8 }}>
            {runDraftRequiredEnvVars.map((key) => (
              <Form.Item
                key={key}
                label={`env.${key}`}
                name={['env', key]}
                rules={[{ required: true, whitespace: true, message: t('flowDebug.ruleEnvValue', { key }) }]}
              >
                <Input />
              </Form.Item>
            ))}
          </Card>
        )}
      </Form>
    </Modal>
  );
}
