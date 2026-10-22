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

import { Alert, AutoComplete, Button, Card, Col, Form, Input, Modal, Row, Tag, message } from 'antd';
import { PlayCircleOutlined, SaveOutlined, SearchOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useEffect, useRef, useState } from 'react';
import { HeaderActionsPortal } from '@app/shell';
import { useRunLaunch, useExternalGatePreflight } from '../hooks';
import { TaskSection } from './TaskSection';
import { RepoSection } from './RepoSection';
import { FlowSection } from './FlowSection';
import { ParamsSection } from './ParamsSection';
import { ReviewSection } from './ReviewSection';
import { RunModelSection } from './RunModelSection';
import { ExternalGateSection, externalGateLaunchReady } from './ExternalGateSection';
import {
  fetchProjectLaunchProfiles,
  saveProjectLaunchProfile,
  searchLaunchProfiles,
  type ProjectLaunchProfile,
} from '../api/launchProfilesApi';
import { applyLaunchProfileToForm } from '../model/launchProfileForm';

const PROFILE_NAME_MAX = 128;
const SEARCH_DEBOUNCE_MS = 250;

export function RunLaunchPage(): JSX.Element {
  const { t } = useTranslation();
  const vm = useRunLaunch();
  const { form, launching, canLaunch, handleLaunch, handleLaunchShortcut, launchConfig } = vm;
  // Late binding внешних гейтов: подсказки/выбор адаптера по префлайту выбранного флоу
  const externalGatePreflight = useExternalGatePreflight(vm.selectedProjectId, vm.selectedFlowCanonical);
  // missing-адаптер или невыбранный choice блокируют запуск, как model-preflight.ready
  const externalGateBindings = Form.useWatch('external_gate_bindings', form) as
    | Record<string, string>
    | undefined;
  const externalGateReady = externalGateLaunchReady(externalGatePreflight.nodes, externalGateBindings);
  const [messageApi, messageContext] = message.useMessage();

  // ───────── поиск конфигураций запуска (кросс-проектный, в хедере) ─────────
  const [searchText, setSearchText] = useState('');
  const [searchResults, setSearchResults] = useState<ProjectLaunchProfile[]>([]);
  const [searching, setSearching] = useState(false);
  const searchSequenceRef = useRef(0);
  const searchTimerRef = useRef<ReturnType<typeof setTimeout> | null>(null);
  // конфигурация, ждущая готовности формы после переключения проекта/флоу
  const pendingProfileRef = useRef<ProjectLaunchProfile | null>(null);
  const [savingProfile, setSavingProfile] = useState(false);
  const [nameModalOpen, setNameModalOpen] = useState(false);
  const [profileName, setProfileName] = useState('');
  const [nameError, setNameError] = useState<string | null>(null);

  const canSaveProfile = Boolean(vm.selectedProjectId && vm.selectedFlowCanonical);

  // ввод → дебаунс-поиск по имени конфигурации, проекту или флоу
  const runSearch = (query: string): void => {
    if (searchTimerRef.current) {
      clearTimeout(searchTimerRef.current);
    }
    const trimmed = query.trim();
    if (!trimmed) {
      searchSequenceRef.current += 1;
      setSearchResults([]);
      setSearching(false);
      return;
    }
    setSearching(true);
    searchTimerRef.current = setTimeout(() => {
      const sequence = ++searchSequenceRef.current;
      void searchLaunchProfiles(trimmed)
        .then((items) => {
          if (sequence === searchSequenceRef.current) {
            setSearchResults(items);
          }
        })
        .catch(() => {
          if (sequence === searchSequenceRef.current) {
            setSearchResults([]);
          }
        })
        .finally(() => {
          if (sequence === searchSequenceRef.current) {
            setSearching(false);
          }
        });
    }, SEARCH_DEBOUNCE_MS);
  };

  useEffect(() => () => {
    if (searchTimerRef.current) {
      clearTimeout(searchTimerRef.current);
    }
  }, []);

  // клик по строке результата: подставляем проект → флоу → поля; конфигурация
  // без ленивых догрузок — всё нужное уже в строке поиска
  const applySearchResult = (profile: ProjectLaunchProfile): void => {
    setSearchText('');
    setSearchResults([]);
    if (vm.selectedProjectId !== profile.project_id) {
      vm.handleProjectChange(profile.project_id);
    }
    if (vm.selectedFlowCanonical !== profile.flow_canonical_name) {
      const flow = vm.flows.find((item) => item.canonical_name === profile.flow_canonical_name);
      if (!flow) {
        messageApi.error(t('runLaunch.launchProfileFlowMissing', { flow: profile.flow_canonical_name }));
        return;
      }
      pendingProfileRef.current = profile;
      vm.handleFlowChange(flow.flow_id);
      return;
    }
    applyLaunchProfileToForm(form, profile);
    messageApi.success(t('runLaunch.launchProfileApplied', { name: profile.name }));
  };

  // применение отложенной конфигурации: смена проекта/флоу сбрасывает env/aliases
  // — подставляем поля только когда форма догнала выбор
  useEffect(() => {
    const pending = pendingProfileRef.current;
    if (!pending || !launchConfig || launchConfig.loading || launchConfig.error) {
      return;
    }
    if (vm.selectedProjectId !== pending.project_id
      || vm.selectedFlowCanonical !== pending.flow_canonical_name) {
      return;
    }
    pendingProfileRef.current = null;
    applyLaunchProfileToForm(form, pending);
    messageApi.success(t('runLaunch.launchProfileApplied', { name: pending.name }));
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [launchConfig, vm.selectedProjectId, vm.selectedFlowCanonical]);

  // ───────── сохранение: имя всегда спрашиваем, дефолта нет ─────────
  const openSaveModal = (): void => {
    setProfileName('');
    setNameError(null);
    setNameModalOpen(true);
  };

  const confirmSaveProfile = async (): Promise<void> => {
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
            icon={<PlayCircleOutlined />}
            onClick={handleLaunch}
            loading={launching}
            disabled={!canLaunch || !externalGateReady}
          >
            {t('runLaunch.launchButton')}
          </Button>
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
        destroyOnClose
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
              <Form layout="vertical" form={form} onKeyDown={handleLaunchShortcut}>
                <div className="run-launch-section run-launch-section-task">
                  <div className="run-launch-section-title">{t('runLaunch.userTaskSectionTitle')}</div>
                  <TaskSection vm={vm} />
                </div>
                <div className="run-launch-section">
                  <div className="run-launch-section-title">{t('runLaunch.launchParameters')}</div>
                  {/* Поиск конфигурации — первой строкой секции: задача задана,
                      подбираем сохранённую конфигурацию под неё */}
                  <AutoComplete
                    className="run-launch-profile-search"
                    value={searchText}
                    open={searchResults.length > 0 || searching}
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
                    onSearch={(value: string) => {
                      setSearchText(value);
                      runSearch(value);
                    }}
                    onSelect={(_value: string, option: { profile?: ProjectLaunchProfile }) => {
                      if (option.profile) {
                        applySearchResult(option.profile);
                      }
                    }}
                    onChange={(value: string) => setSearchText(value)}
                    notFoundContent={searching ? undefined : t('runLaunch.launchProfileNoneFound')}
                  >
                    <Input
                      allowClear
                      prefix={<SearchOutlined />}
                      placeholder={t('runLaunch.launchProfileSearchPlaceholder')}
                    />
                  </AutoComplete>
                  <RepoSection vm={vm} />
                  <FlowSection vm={vm} />
                  <RunModelSection vm={vm} />
                  <ExternalGateSection
                    nodes={externalGatePreflight.nodes}
                    loading={externalGatePreflight.loading}
                  />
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
