/**
 * RunLaunchPage — композитор страницы запуска прогона.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:506-914 (return JSX).
 *
 * Декомпозиция GOD-страницы (916 строк) на секции:
 *   - поиск конфигурации запуска — именованные конфигурации проекта,
 *     применяются явным выбором (значения грузятся лениво после выбора);
 *   - RepoSection:   проект/репозитории/branch-overrides/alias-mapping
 *   - FlowSection:   flow-select + artifacts repository
 *   - ParamsSection: feature_request, env-vars, publish/gate modes, work_branch, hooks
 *   - Flow Parameters (skills/subagents summary) — в левой колонке под Launch Parameters,
 *     как в v1 (RunLaunch.jsx:855-881). Раньше порт ошибочно уносил её в правую колонку.
 *   - ReviewSection: предпросмотр графа (правая колонка, только preview-card).
 *
 * Машиная граница ui→api: страница не делает apiRequest — только через useRunLaunch (→ api/).
 * Исключение — конфигурации запуска: их поиск/чтение/сохранение живут в отдельном
 * api-модуле launchProfilesApi и не смешиваются с потоком запуска.
 *
 * R9 DOM-контракт: классы `run-launch-page`, `run-launch-grid`, `run-launch-left`,
 * `run-launch-left-column`, `run-launch-form-card`, `run-launch-section`,
 * `run-launch-section-title`, `run-launch-section-params`, `run-launch-meta`,
 * `run-launch-param-section`, `run-launch-param-header`, `flow-preview-list`,
 * `run-launch-right`, `page-header`, `page-header-controls` сохранены дословно.
 * Кнопка Launch — внутри HeaderActionsPortal (как в v1).
 */

import { Alert, Button, Card, Col, Form, Input, Modal, Row, Select, Spin, Tag, message } from 'antd';
import { PlayCircleOutlined, SaveOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useEffect, useRef, useState } from 'react';
import { HeaderActionsPortal } from '@app/shell';
import {
  useRunLaunch,
  useExternalGatePreflight,
  useLaunchProfileSearch,
  fetchProjectLaunchProfiles,
  saveProjectLaunchProfile,
} from '../hooks';
import { TaskSection } from './TaskSection';
import { RepoSection } from './RepoSection';
import { FlowSection } from './FlowSection';
import { McpPreflightSection } from './McpPreflightSection';
import { ParamsSection } from './ParamsSection';
import { ReviewSection } from './ReviewSection';
import { RunModelSection } from './RunModelSection';
import { ExternalGateSection, availableExternalGateBindings, externalGateLaunchReady } from './ExternalGateSection';
import { applyLaunchProfileToForm } from '../model/launchProfileForm';
import type { ProjectLaunchProfile } from '../model/launchProfileTypes';

const PROFILE_NAME_MAX = 128;

export function RunLaunchPage(): JSX.Element {
  const { t } = useTranslation();
  const vm = useRunLaunch();
  const { form, launching, retryAvailable, canLaunch, handleLaunch, handleLaunchShortcut, handleNewLaunch,
    launchConfig } = vm;
  // Late binding внешних гейтов: подсказки/выбор адаптера по префлайту выбранного флоу
  const externalGatePreflight = useExternalGatePreflight(vm.selectedProjectId, vm.selectedFlowCanonical);
  // missing-адаптер или невыбранный choice блокируют запуск, как model-preflight.ready
  const externalGateBindings = Form.useWatch('external_gate_bindings', form) as
    | Record<string, string>
    | undefined;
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

  // ───────── поиск конфигураций запуска (кросс-проектный) ─────────
  // дебаунс/sequence/отмена — внутри хука; страница только потребляет результаты
  const {
    open: profileListOpen,
    setOpen: setProfileListOpen,
    searchText,
    setSearchText,
    results: searchResults,
    status: searchStatus,
    searching,
  } = useLaunchProfileSearch();
  const [selectedProfile, setSelectedProfile] = useState<{ value: string; label: string }>();
  // конфигурация, ждущая готовности формы после переключения проекта/флоу
  const pendingProfileRef = useRef<ProjectLaunchProfile | null>(null);
  const [profileApplying, setProfileApplying] = useState(false);
  const [savingProfile, setSavingProfile] = useState(false);
  const [nameModalOpen, setNameModalOpen] = useState(false);
  const [profileName, setProfileName] = useState('');
  const [nameError, setNameError] = useState<string | null>(null);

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
    applyLaunchProfileToForm(form, profile);
    setSelectedProfile({ value: profile.id, label: profile.name });
    messageApi.success(t('runLaunch.launchProfileApplied', { name: profile.name }));
  };

  // клик по строке результата: подставляем проект → флоу → поля; конфигурация
  // без ленивых догрузок — всё нужное уже в строке поиска
  const applySearchResult = (profile: ProjectLaunchProfile): void => {
    // Проверяем сценарий до смены проекта, чтобы отказ не менял текущую форму.
    const flow = vm.flows.find((item) => item.canonical_name === profile.flow_canonical_name);
    if (!flow) {
      messageApi.error(t('runLaunch.launchProfileFlowMissing', { flow: profile.flow_canonical_name }));
      return;
    }
    setProfileListOpen(false);
    setSearchText('');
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
      vm.handleProjectChange(profile.project_id);
    }
    if (vm.selectedFlowCanonical !== profile.flow_canonical_name) {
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

  // ───────── сохранение: имя всегда спрашиваем, дефолта нет ─────────
  const canSendLaunch = retryAvailable || (canLaunch && externalGateReady);
  const launchFromForm = (): void => {
    if (!canUseForm() || !canSendLaunch) return;
    void handleLaunch();
  };

  const launchShortcutFromForm = (event: Parameters<typeof handleLaunchShortcut>[0]): void => {
    if (!canUseForm() || !canSendLaunch) {
      if (event.key === 'Enter' && (event.ctrlKey || event.metaKey)) event.preventDefault();
      return;
    }
    handleLaunchShortcut(event);
  };

  const openSaveModal = (): void => {
    if (!canUseForm()) return;
    setProfileName('');
    setNameError(null);
    setNameModalOpen(true);
  };

  const confirmSaveProfile = async (): Promise<void> => {
    if (!canUseForm()) return;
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
      // существующее имя = обновление той конфигурации (CAS по её свежей версии);
      // новое имя = новая конфигурация
      const current = await fetchProjectLaunchProfiles(vm.selectedProjectId);
      if (!canUseForm()) return;
      const existing = current.find((item) => item.name === name);
      await saveProjectLaunchProfile(vm.selectedProjectId, {
        name,
        flow_canonical_name: vm.selectedFlowCanonical,
        flow_repository_alias: values.flow_repository_alias ?? null,
        publish_mode: values.publish_mode,
        gate_mode: values.gate_mode,
        external_gate_bindings: (values.external_gate_bindings as Record<string, string>) ?? {},
        expected_resource_version: existing ? existing.resource_version : null,
      });
      setNameModalOpen(false);
      messageApi.success(t('runLaunch.launchProfileSaved'));
    } catch (error) {
      messageApi.error(error instanceof Error ? error.message : String(error));
    } finally {
      setSavingProfile(false);
    }
  };

  return (
    <div className="run-launch-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button
            type="primary"
            icon={<PlayCircleOutlined aria-hidden="true" />}
            onClick={launchFromForm}
            loading={launching}
            disabled={!formActionsReady || !canSendLaunch}
          >
            {t(retryAvailable ? 'runLaunch.retryLaunchButton' : 'runLaunch.launchButton')}
          </Button>
          {retryAvailable && (
            <Button
              disabled={launching || !formActionsReady || !canLaunch || !externalGateReady}
              onClick={() => { if (canUseForm() && canLaunch && externalGateReady) void handleNewLaunch(); }}
            >
              {t('runLaunch.separateLaunchButton')}
            </Button>
          )}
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
      </HeaderActionsPortal>
      {messageContext}
      <Modal
        title={t('runLaunch.launchProfileNameTitle')}
        open={nameModalOpen}
        onOk={() => void confirmSaveProfile()}
        onCancel={() => setNameModalOpen(false)}
        okText={t('runLaunch.launchProfileSave')}
        cancelText={t('common.cancel')}
        confirmLoading={savingProfile}
        okButtonProps={{ disabled: !canSaveProfile }}
        destroyOnHidden
      >
        <div className="run-launch-profile-name-field">
          <Input
            autoFocus
            maxLength={PROFILE_NAME_MAX}
            value={profileName}
            placeholder={t('runLaunch.launchProfileNamePlaceholder')}
            onChange={(event) => {
              setProfileName(event.target.value);
              setNameError(null);
            }}
            onPressEnter={() => void confirmSaveProfile()}
          />
          {nameError && <Alert type="error" showIcon message={nameError} />}
        </div>
      </Modal>
      <Row gutter={[16, 16]} className="run-launch-grid">
        <Col xs={24} lg={12} className="run-launch-left">
          <div className="run-launch-left-column">
            <Card className="run-launch-form-card">
              <Form layout="vertical" form={form} onKeyDown={launchShortcutFromForm}>
                <div className="run-launch-section run-launch-section-task">
                  <div className="run-launch-section-title">{t('runLaunch.userTaskSectionTitle')}</div>
                  <TaskSection vm={vm} />
                </div>
                <div className="run-launch-section">
                  <div className="run-launch-section-title">{t('runLaunch.launchParameters')}</div>
                  {/* Поиск конфигурации — первой строкой секции: задача задана,
                      подбираем сохранённую конфигурацию под неё */}
                  <Select
                    className="run-launch-profile-search"
                    aria-label={t('runLaunch.launchProfileSearchPlaceholder')}
                    placeholder={t('runLaunch.launchProfileSearchPlaceholder')}
                    showSearch
                    filterOption={false}
                    allowClear
                    labelInValue
                    value={selectedProfile ?? null}
                    searchValue={searchText}
                    open={profileListOpen}
                    loading={searching}
                    onOpenChange={setProfileListOpen}
                    notFoundContent={searchStatus === 'error' ? (
                      <Alert type="error" showIcon message={t('runLaunch.launchProfileSearchError')} />
                    ) : searching ? (
                      <span className="run-launch-profile-search-status" role="status">
                        <Spin size="small" />
                        <span>{t('common.loading')}</span>
                      </span>
                    ) : searchStatus === 'success' ? t('runLaunch.launchProfileNoneFound') : null}
                    options={searchResults.map((item) => ({
                      value: item.id,
                      profile: item,
                      label: (
                        <div className="run-launch-profile-search-option">
                          <span className="run-launch-profile-search-name">{item.name}</span>
                          <span className="run-launch-profile-search-flow">({item.flow_canonical_name})</span>
                          {item.project_name && (
                            <span className="run-launch-profile-search-project">{item.project_name}</span>
                          )}
                        </div>
                      ),
                    }))}
                    onSearch={(value: string) => setSearchText(value)}
                    onSelect={(_value, option: { profile?: ProjectLaunchProfile }) => {
                      if (option.profile) {
                        applySearchResult(option.profile);
                      }
                    }}
                    onClear={() => {
                      setPendingProfile(null);
                      setSelectedProfile(undefined);
                      setSearchText('');
                    }}
                  />
                  <RepoSection vm={vm} />
                  <div className="run-launch-flow-setup">
                    <FlowSection vm={vm} />
                    {vm.selectedProjectId && vm.selectedFlowCanonical && (
                      <McpPreflightSection preflight={vm.mcpPreflight} />
                    )}
                    <ExternalGateSection
                      requiredEnvKeys={vm.requiredEnvVars}
                      nodes={externalGatePreflight.nodes}
                      loading={externalGatePreflight.loading}
                    />
                  </div>
                  <RunModelSection vm={vm} />
                  <ParamsSection vm={vm} />
                </div>
                <div className="run-launch-section run-launch-section-params">
                  <div className="run-launch-section-title">{t('runLaunch.flowParameters')}</div>
                  <div className="run-launch-meta">
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>{t('runLaunch.expectedSkills')}</div>
                        <Tag>{(launchConfig?.skills || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.skills || []).length > 0
                          ? launchConfig.skills.map((skill) => `> ${skill}`).join('\n')
                          : '—'}
                      </div>
                    </div>
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>{t('runLaunch.expectedSubagents')}</div>
                        <Tag>{(launchConfig?.subagents || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.subagents || []).length > 0
                          ? launchConfig.subagents.map((subagent) => `> ${subagent}`).join('\n')
                          : '—'}
                      </div>
                    </div>
                  </div>
                </div>
              </Form>
            </Card>
          </div>
        </Col>
        <Col xs={24} lg={12} className="run-launch-right">
          <ReviewSection vm={vm} />
        </Col>
      </Row>
    </div>
  );
}
