import { Alert, Button, Card, Col, Form, Input, Modal, Row, Tag, message } from 'antd';
import { ArrowUpOutlined, PlayCircleOutlined, SaveOutlined, SettingOutlined, UpOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useContext, useEffect, useRef, useState } from 'react';
import { RunViewContext } from '@shared/lib/runView';
import { HeaderActionsPortal } from '@app/shell';
import {
  useRunLaunch,
  useExternalGatePreflight,
  useLaunchProfileSearch,
  fetchProjectLaunchProfiles,
  saveProjectLaunchProfile,
} from '../hooks';
import { LaunchProfileSelect } from './LaunchProfileSelect';
import { TaskSection } from './TaskSection';
import { RepoSection } from './RepoSection';
import { FlowSection } from './FlowSection';
import { McpPreflightSection } from './McpPreflightSection';
import { AttachmentField, ParamsSection } from './ParamsSection';
import { ReviewSection } from './ReviewSection';
import { RunModelSection } from './RunModelSection';
import { ExternalGateSection, availableExternalGateBindings, externalGateLaunchReady } from './ExternalGateSection';
import { applyLaunchProfileToForm } from '../model/launchProfileForm';
import type { ProjectLaunchProfile, RunLaunchFormValues } from '../model';
import { LaunchSummary } from './LaunchSummary';
import { useLaunchIssue } from './useLaunchIssue';
import './launchSimple.css';

const PROFILE_NAME_MAX = 128;

function sortedEntries(values?: Record<string, unknown>) {
  return Object.entries(values ?? {}).sort(([a], [b]) => a < b ? -1 : a > b ? 1 : 0);
}

export function RunLaunchPage(): JSX.Element {
  const { t } = useTranslation();
  const mode = useContext(RunViewContext);
  const [expanded, setExpanded] = useState(false);
  const compact = mode === 'simple' && !expanded;
  useEffect(() => setExpanded(false), [mode]);
  const vm = useRunLaunch();
  const { form, launching, retryAvailable, canLaunch, handleLaunch, handleLaunchShortcut, handleNewLaunch,
    launchConfig } = vm;
  // Late binding внешних гейтов: подсказки/выбор адаптера по префлайту выбранного флоу
  const externalGatePreflight = useExternalGatePreflight(vm.selectedProjectId, vm.selectedFlowCanonical);
  // missing-адаптер или невыбранный choice блокируют запуск, как model-preflight.ready
  const values = (Form.useWatch([], { form, preserve: true }) ?? {}) as RunLaunchFormValues;
  const externalGateBindings = values.external_gate_bindings;
  const preflightCurrent = Boolean(vm.selectedProjectId && vm.selectedFlowCanonical
    && !externalGatePreflight.loading && !externalGatePreflight.error
    && externalGatePreflight.resolvedFor === `${vm.selectedProjectId}\u0000${vm.selectedFlowCanonical}`);
  const externalGateReady = preflightCurrent
    && externalGateLaunchReady(externalGatePreflight.nodes, externalGateBindings);
  const [messageApi, messageContext] = message.useMessage();

  useEffect(() => {
    if (!vm.selectedProjectId || !vm.selectedFlowCanonical || externalGatePreflight.loading
      || externalGatePreflight.error || externalGatePreflight.resolvedFor
        !== `${vm.selectedProjectId}\u0000${vm.selectedFlowCanonical}` || !externalGateBindings) return;
    const available = availableExternalGateBindings(externalGatePreflight.nodes, externalGateBindings);
    if (Object.keys(available).length === Object.keys(externalGateBindings).length) return;
    form.setFieldValue('external_gate_bindings', available);
    messageApi.warning(t('runLaunch.prefillExternalGateChoose'));
  }, [externalGatePreflight.nodes, externalGatePreflight.loading, externalGatePreflight.error,
    externalGatePreflight.resolvedFor, externalGateBindings, form, messageApi, t,
    vm.selectedProjectId, vm.selectedFlowCanonical]);

  const search = useLaunchProfileSearch(compact ? vm.selectedProjectId : undefined);
  const [existingProfile, setExistingProfile] = useState<ProjectLaunchProfile>();
  const [baseline, setBaseline] = useState('');
  const settingsKey = (values: RunLaunchFormValues) => JSON.stringify([
    values.repository_aliases?.map(alias => [alias, values.repository_branch_overrides?.[alias]?.trim() || '']),
    sortedEntries(vm.repositoryAliasMapping),
    values.flow_repository_alias, values.publish_mode, values.gate_mode, values.work_branch || '',
    sortedEntries(values.external_gate_bindings), sortedEntries(values.env),
    // The automatic model may arrive after the profile.
    values.run_model === vm.modelPreflight?.data?.selected_model ? undefined : values.run_model,
  ]);
  const [selectedProfile, setSelectedProfile] = useState<{ value: string; label: string }>();
  // конфигурация, ждущая готовности формы после переключения проекта/флоу
  const pendingProfileRef = useRef<ProjectLaunchProfile | null>(null);
  const [profileApplying, setProfileApplying] = useState(false);
  const [savingProfile, setSavingProfile] = useState(false);
  const [nameModalOpen, setNameModalOpen] = useState(false);
  const [profileName, setProfileName] = useState('');
  const [nameError, setNameError] = useState<string | null>(null);

  const changed = Boolean(selectedProfile && baseline !== settingsKey(values));
  const issue = useLaunchIssue(vm, values, externalGatePreflight, externalGateReady, profileApplying);
  const formContextReady = Boolean(
    vm.selectedProjectId && vm.selectedFlowId && vm.selectedFlowCanonical
    && !launchConfig.loading && !launchConfig.error
    && launchConfig.projectId === vm.selectedProjectId
    && launchConfig.flowId === vm.selectedFlowId
    && launchConfig.flow?.canonical_name === vm.selectedFlowCanonical,
  );
  const formActionsReady = formContextReady && !profileApplying;
  const formActionsReadyRef = useRef(formActionsReady);
  formActionsReadyRef.current = formActionsReady;
  const canUseForm = (): boolean => formActionsReadyRef.current && pendingProfileRef.current === null;
  const canSaveProfile = formActionsReady;

  const setPendingProfile = (profile: ProjectLaunchProfile | null): void => {
    pendingProfileRef.current = profile;
    setProfileApplying(profile !== null);
  };

  const profileContextReady = (profile: ProjectLaunchProfile): boolean =>
    !launchConfig.loading && !launchConfig.error
    && launchConfig.projectId === profile.project_id
    && launchConfig.flowId === vm.selectedFlowId
    && launchConfig.flow?.canonical_name === profile.flow_canonical_name;

  const commitProfile = (profile: ProjectLaunchProfile): void => {
    form.setFieldValue('external_gate_bindings', {});
    applyLaunchProfileToForm(form, profile);
    setBaseline(settingsKey(form.getFieldsValue(true)));
    setSelectedProfile({ value: profile.id, label: profile.name });
    messageApi.success(t('runLaunch.launchProfileApplied', { name: profile.name }));
  };

  // клик по строке результата: подставляем проект → флоу → поля; конфигурация
  // без ленивых догрузок — всё нужное уже в строке поиска
  const applySearchResult = (profile: ProjectLaunchProfile): void => {
    // Проверяем сценарий до смены проекта, чтобы отказ не менял текущую форму.
    const flow = vm.flows.find((item) => item.canonical_name === profile.flow_canonical_name);
    if (!flow || profile.flow_status !== 'ok') {
      messageApi.error(t('runLaunch.launchProfileFlowMissing', { flow: profile.flow_canonical_name }));
      return;
    }
    vm.cancelPrefill();
    search.setOpen(false);
    setPendingProfile(null);
    if (vm.selectedProjectId === profile.project_id
      && vm.selectedFlowCanonical === profile.flow_canonical_name
      && profileContextReady(profile)) {
      commitProfile(profile);
      return;
    }
    setSelectedProfile(undefined);
    setPendingProfile(profile);
    if (vm.selectedProjectId !== profile.project_id) {
      form.setFieldsValue({ work_branch: undefined, run_model: undefined });
      form.setFieldValue('env', {});
      vm.handleProjectChange(profile.project_id);
    }
    if (vm.selectedFlowCanonical !== profile.flow_canonical_name) {
      form.setFieldValue('env', {});
      vm.handleFlowChange(flow.flow_id);
    }
  };

  // применение отложенной конфигурации: смена проекта/флоу сбрасывает env/aliases
  // — подставляем поля только когда форма догнала выбор
  useEffect(() => {
    const pending = pendingProfileRef.current;
    if (!pending) return;
    if (vm.selectedProjectId !== pending.project_id
      || vm.selectedFlowCanonical !== pending.flow_canonical_name) {
      setPendingProfile(null);
      return;
    }
    if (launchConfig.projectId !== pending.project_id || launchConfig.flowId !== vm.selectedFlowId
      || launchConfig.loading) {
      return;
    }
    if (launchConfig.error) {
      setPendingProfile(null);
      return;
    }
    if (!profileContextReady(pending)) return;
    setPendingProfile(null);
    commitProfile(pending);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [launchConfig, vm.selectedProjectId, vm.selectedFlowId, vm.selectedFlowCanonical]);

  const resetSelection = () => {
    vm.cancelPrefill();
    setSelectedProfile(undefined);
    setPendingProfile(null);
    search.setOpen(false);
  };
  const editor = {
    ...vm,
    handleProjectChange: (id: string) => {
      resetSelection();
      vm.handleProjectChange(id);
      vm.handleFlowChange('');
      form.setFieldsValue({ work_branch: undefined, publish_mode: undefined, gate_mode: 'require_all_gates' });
    },
    handleFlowChange: (id: string) => {
      resetSelection();
      form.setFieldValue('env', {});
      form.setFieldValue('external_gate_bindings', {});
      vm.handleFlowChange(id);
    },
  };
  const newReady = formActionsReady && canLaunch && externalGateReady && !issue;
  const canSendLaunch = retryAvailable || newReady;
  const launchFromForm = (): void => {
    if (!retryAvailable && (!canUseForm() || !newReady)) return;
    void handleLaunch();
  };

  const launchShortcutFromForm = (event: React.KeyboardEvent<HTMLFormElement>): void => {
    if (event.nativeEvent.isComposing || nameModalOpen || !canSendLaunch || (!retryAvailable && !canUseForm())) {
      if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) event.preventDefault();
      return;
    }
    handleLaunchShortcut(event);
  };

  const page = useRef<HTMLDivElement>(null);
  const showParameters = (field?: string) => {
    setExpanded(true);
    if (!field) return;
    if (field === 'mapping') vm.setRepositoryMappingOpen(() => true);
    requestAnimationFrame(() => {
      const input = field === 'mapping'
        ? page.current?.querySelector<HTMLElement>('.run-launch-alias-mapping-fields input:enabled')
        : document.getElementById(field);
      input?.focus();
      input?.scrollIntoView?.({ block: 'center' });
    });
  };

  const openSaveModal = (): void => {
    if (!canUseForm()) return;
    setExistingProfile(undefined);
    setProfileName('');
    setNameError(null);
    setNameModalOpen(true);
  };

  const confirmSaveProfile = async (): Promise<void> => {
    if (!canUseForm() || savingProfile) return;
    const name = profileName.trim();
    if (!name) {
      setNameError(t('runLaunch.launchProfileNameRequired'));
      return;
    }
    if (!vm.selectedProjectId || !vm.selectedFlowCanonical) {
      return;
    }
    setSavingProfile(true);
    try {
      // Задача (описание + файлы) — не часть конфигурации: сохраняются только
      // системные параметры запуска
      const values = form.getFieldsValue([
        'flow_repository_alias',
        'publish_mode',
        'gate_mode',
        'external_gate_bindings',
      ]);
      if (!existingProfile) {
        const current = await fetchProjectLaunchProfiles(vm.selectedProjectId);
        if (!canUseForm()) return;
        const existing = current.find(item => item.name === name);
        if (existing) {
          setExistingProfile(existing);
          return;
        }
      }
      const saved = await saveProjectLaunchProfile(vm.selectedProjectId, {
        name,
        flow_canonical_name: vm.selectedFlowCanonical,
        flow_repository_alias: values.flow_repository_alias ?? null,
        publish_mode: values.publish_mode,
        gate_mode: values.gate_mode,
        external_gate_bindings: (values.external_gate_bindings as Record<string, string>) ?? {},
        expected_resource_version: existingProfile?.resource_version ?? null,
      });
      setSelectedProfile({ value: saved.id, label: saved.name });
      setBaseline(settingsKey(form.getFieldsValue(true)));
      setNameModalOpen(false);
      messageApi.success(t('runLaunch.launchProfileSaved'));
    } catch (error) {
      messageApi.error(error instanceof Error ? error.message : String(error));
    } finally {
      setSavingProfile(false);
    }
  };

  const send = compact && !retryAvailable;
  const launchLabel = t(retryAvailable ? 'runLaunch.retryLaunchButton' : 'runLaunch.launchButton');
  const launchButtons = (
    <>
      <Button
        type={send ? 'text' : 'primary'}
        shape={send ? 'circle' : 'default'}
        className={send ? 'launch-send' : undefined}
        aria-label={launchLabel}
        aria-keyshortcuts="Control+Enter Meta+Enter"
        title={send ? launchLabel : undefined}
        data-testid="launch-run"
        icon={send ? <ArrowUpOutlined /> : <PlayCircleOutlined aria-hidden="true" />}
        onClick={launchFromForm}
        loading={launching}
        disabled={!canSendLaunch}
      >
        {!send && launchLabel}
      </Button>
      {retryAvailable && (
        <Button
          disabled={launching || !newReady}
          onClick={() => { if (canUseForm() && newReady) void handleNewLaunch(); }}
        >
          {t('runLaunch.separateLaunchButton')}
        </Button>
      )}
    </>
  );
  const toggle = mode === 'simple' && (
    <Button type="text" data-testid="launch-parameters" aria-controls="launch-settings launch-advanced launch-preview"
      aria-expanded={!compact} icon={compact ? <SettingOutlined /> : <UpOutlined />}
      onClick={() => setExpanded(!expanded)}>
      {t(compact ? 'runView.expand' : 'runView.collapse')}
    </Button>
  );

  return (
    <div ref={page} className={`run-launch-page${compact ? ' launch-compact' : ''}`}>
      {!compact && <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          {launchButtons}
          <Button
            icon={<SaveOutlined />}
            onClick={openSaveModal}
            loading={savingProfile}
            disabled={!canSaveProfile}
            title={t('runLaunch.launchProfileSaveHint')}
          >
            {t('runLaunch.launchProfileSave')}
          </Button>
        </div>
      </HeaderActionsPortal>}
      {messageContext}
      <Modal
        title={t('runLaunch.launchProfileNameTitle')}
        open={nameModalOpen}
        onOk={() => void confirmSaveProfile()}
        onCancel={() => { if (!savingProfile) setNameModalOpen(false); }}
        okText={t(existingProfile ? 'runView.update' : 'runLaunch.launchProfileSave')}
        cancelText={t('common.cancel')}
        confirmLoading={savingProfile}
        okButtonProps={{ disabled: !canSaveProfile }}
        destroyOnHidden
      >
        <div className="run-launch-profile-name-field">
          <Input
            disabled={savingProfile}
            autoFocus
            maxLength={PROFILE_NAME_MAX}
            value={profileName}
            placeholder={t('runLaunch.launchProfileNamePlaceholder')}
            onChange={(event) => {
              setExistingProfile(undefined);
              setProfileName(event.target.value);
              setNameError(null);
            }}
            onPressEnter={() => void confirmSaveProfile()}
          />
          {existingProfile && <Alert type="warning" showIcon message={t('runView.exists')}
            description={existingProfile.shared_with_product_owner ? t('runView.unshare') : undefined} />}
          {nameError && <Alert type="error" showIcon message={nameError} />}
        </div>
      </Modal>
      <Row gutter={[16, 16]} className="run-launch-grid">
        <Col xs={24} lg={compact ? 24 : 12} className="run-launch-left">
          <div className="run-launch-left-column">
            <Card className="run-launch-form-card">
              <Form layout="vertical" form={form} onKeyDown={launchShortcutFromForm}
                onValuesChange={changes => {
                  // Only a new launch configuration supersedes the pending retry.
                  if (Object.keys(changes).some(key => key !== 'feature_request' && key !== 'user_files')) vm.cancelPrefill();
                }}>
                <div className="run-launch-section run-launch-section-task">
                  {compact ? <h1><label htmlFor="run-launch-feature-request">{t('runView.heading')}</label></h1> : (
                    <div className="run-launch-section-title launch-task-title">
                      {t('runLaunch.userTaskSectionTitle')}{toggle}
                    </div>
                  )}
                  <TaskSection vm={vm} compact={compact} />
                </div>
                <div className="run-launch-section launch-picks">
                  <div className="run-launch-section-title">{t('runLaunch.launchParameters')}</div>
                  {compact && <AttachmentField compact />}
                  <LaunchProfileSelect compact={compact} search={search} projectId={vm.selectedProjectId}
                    manual={Boolean(vm.selectedFlowId)} selectedProfile={selectedProfile}
                    onSelect={applySearchResult} onClear={resetSelection} />
                  <RepoSection vm={editor} />
                  <div id="launch-settings" hidden={compact}>
                    <div className="run-launch-flow-setup">
                      <FlowSection vm={editor} />
                      {vm.selectedProjectId && vm.selectedFlowCanonical && (
                        <McpPreflightSection preflight={vm.mcpPreflight} />
                      )}
                      <ExternalGateSection
                        requiredEnvKeys={vm.requiredEnvVars}
                        nodes={externalGatePreflight.nodes}
                        loading={externalGatePreflight.loading}
                      />
                    </div>
                  </div>
                  <RunModelSection vm={vm} compact={compact} />
                  {compact && <div className="launch-inline-buttons">{launchButtons}</div>}
                  <div id="launch-advanced" hidden={compact}>
                    <ParamsSection vm={vm} />
                  </div>
                </div>
                {compact && <>
                  <div className="launch-below">
                    {formContextReady && <LaunchSummary vm={vm} values={values} changed={changed} />}
                    {toggle}
                  </div>
                  {!!vm.modelPreflight?.data?.unavailable_model_nodes?.length && (
                    <Alert type="warning" showIcon message={t('runLaunch.modelsUnavailableNodes', {
                      count: vm.modelPreflight.data.unavailable_model_nodes.length,
                    })} />
                  )}
                  {values.publish_mode === 'direct_push' && <Alert type="warning" showIcon message={t('runLaunch.warningDirectPush')} />}
                </>}
                {issue && (compact || externalGatePreflight.error || launchConfig.error ||
                  issue.field === 'publish_mode' || (vm.requestedProjectUnavailable && !vm.selectedProjectId) ||
                  issue.field === 'mapping' || issue.field.startsWith('env_')) ? (
                  <div className="launch-issue" role="status">
                    {search.emptyProject && !vm.selectedFlowId && issue.field === 'flow_id' ? t('runLaunch.launchProfileNoneFound') : issue.message}
                    {(compact || issue.field === 'mapping') && issue.field && <Button type="link" onClick={() => showParameters(issue.field)}>
                      {t(vm.selectedFlowId ? 'runView.open' : 'runView.setup')}
                    </Button>}
                    {issue.retry && <Button type="link" onClick={issue.retry}>{t('common.retry')}</Button>}
                  </div>
                ) : null}
                {!compact && (
                  <div className="run-launch-section run-launch-section-params">
                    <div className="run-launch-section-title">{t('runLaunch.flowParameters')}</div>
                    <div className="run-launch-meta">
                      {([
                        [t('runLaunch.expectedSkills'), launchConfig.skills],
                        [t('runLaunch.expectedSubagents'), launchConfig.subagents],
                      ] as const).map(([label, items]) => (
                        <div key={label} className="run-launch-param-section">
                          <div className="run-launch-param-header"><div>{label}</div><Tag>{items.length}</Tag></div>
                          <div className="mono flow-preview-list">
                            {items.map(item => `> ${item}`).join('\n') || '—'}
                          </div>
                        </div>
                      ))}
                    </div>
                  </div>
                )}
              </Form>
            </Card>
          </div>
        </Col>
        <Col xs={24} lg={12} id="launch-preview" hidden={compact} className="run-launch-right">
          <ReviewSection vm={vm} visible={!compact} />
        </Col>
      </Row>
    </div>
  );
}
