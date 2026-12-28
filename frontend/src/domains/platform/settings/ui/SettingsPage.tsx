/**
 * SettingsPage — thin composer для platform/settings.
 * Дословный порт render-части из pages/Settings.jsx (function Settings → return (...)).
 *
 * Состояние — в useSettings. UI-секции state-less: RuntimeSettingsSection,
 * CatalogSettingsSection, GitSettingsSection, ApiKeysSection.
 */

import { useEffect } from 'react';
import { Button, Form, Input, Modal, Select, Space, Typography } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import {
  canEditSettings,
  isAdmin,
  getMonacoThemeName,
  canEditMcpSettings,
  useAuth,
  useThemeMode,
} from '@shared/index';
import { useSettings } from '../hooks';
import { SETTINGS_SECTIONS } from '../lib';
import type { ProviderFormValues, SettingsFormValues } from '../model';
import { ApiKeysSection } from './ApiKeysSection';
import { useWorkerSelection } from '../hooks/useWorkerSelection';
import { WorkerDetails } from './WorkerDetails';
import { WorkersTable } from './WorkersTable';
import { UserActivitySettingsSection } from '@domains/activity';
import { SettingSection } from './SettingSection';
import { CatalogSettingsSection } from './CatalogSettingsSection';
import { GitSettingsSection } from './GitSettingsSection';
import { McpServersSection } from './McpServersSection';
import { RepairCatalogModal } from './RepairCatalogModal';
import { RuntimeSettingsSection } from './RuntimeSettingsSection';
import { ServerStateSection } from './ServerStateSection';
import { SystemJobsSection } from './SystemJobsSection';

const { Text } = Typography;

export function SettingsPage(): JSX.Element {
  const { t } = useTranslation();
  const { user } = useAuth();
  const [searchParams, setSearchParams] = useSearchParams();
  const requestedSection = searchParams.get('section');
  // Настройки журнала действий — только администратор: остальным раздел закрыт и в API.
  // Раздел берётся по доступному списку, а не по запрошенному: иначе раздел видно тем, кому он закрыт.
  const sections = isAdmin(user)
    ? SETTINGS_SECTIONS
    : SETTINGS_SECTIONS.filter(({ key }) => key !== 'user-activity');
  const sectionMeta = sections.find(({ key }) => key === requestedSection) ?? sections[0];
  const activeSection = sectionMeta.key;
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  const [form] = Form.useForm<SettingsFormValues>();
  const [providerForm] = Form.useForm<ProviderFormValues>();
  const isReadOnlySettings = !canEditSettings(user);
  const isReadOnlyMcpSettings = !canEditMcpSettings(user);
  const showRuntimeSettings = activeSection === 'execution';
  const showWorkers = activeSection === 'workers';
  const showObservability = activeSection === 'background-jobs' || activeSection === 'cleanup-metrics';
  const workerSelection = useWorkerSelection(showWorkers || showRuntimeSettings);
  const settings = useSettings(isReadOnlySettings);
  const {
    loading,
    saving,
    initialValues,
    savedAgentConfiguration,
    scmProviderOptions,
    scmProviderConfigs,
    codingAgentValue,
    commandAgent,
    repairModalOpen,
    setRepairModalOpen,
    providerModalOpen,
    setProviderModalOpen,
    editingProvider,
    setEditingProvider,
    deleteProviderTarget,
    deleteProviderUsage,
    deleteProviderLoading,
    handleCodingAgentChange,
    handleSaveRuntime,
    handleSaveCatalog,
    runRepair,
    submitProvider,
    openDeleteProviderModal,
    cancelDeleteProvider,
    confirmDeleteProvider,
    loadAgentCommandDefaults,
    loadAgentSettingsDefaults,
    setFormInstance,
  } = settings;

  // Bind form to hook on mount.
  useEffect(() => {
    setFormInstance(form);
  }, [form, setFormInstance]);

  const selectedProviderType = Form.useWatch('scm_provider', providerForm);
  const selectedProviderTypeOption = scmProviderOptions.find(
    (option) => option.value === selectedProviderType,
  );

  const isFormSection = showRuntimeSettings || activeSection === 'catalog' || activeSection === 'git';
  const runtimeReadOnly = isReadOnlySettings || !savedAgentConfiguration || commandAgent !== codingAgentValue;

  const handleOpenProviderModal = (provider: typeof editingProvider) => {
    const defaultProviderType =
      scmProviderOptions.find((option) => option.default_provider)?.value ||
      scmProviderOptions[0]?.value ||
      '';
    const providerType = provider
      ? scmProviderOptions.find((option) => option.value === provider.scm_provider)?.value
      : defaultProviderType;
    const defaultApiBaseUrl =
      scmProviderOptions.find((option) => option.value === providerType)?.default_api_base_url ||
      '';
    setEditingProvider(provider);
    providerForm.setFieldsValue({
      name: provider?.name || '',
      scm_provider: providerType,
      api_base_url: provider?.api_base_url || defaultApiBaseUrl,
      username: provider?.username || '',
      api_token: provider?.token_masked ? '********' : '',
    });
    setProviderModalOpen(true);
  };

  return (
    <div className="settings-page">
      <HeaderActionsPortal>
        {isFormSection && (
          <div className="page-header page-header-controls">
            <Space>
              <Button
                type="primary"
                onClick={() => {
                  if (activeSection === 'catalog' || activeSection === 'git') {
                    void handleSaveCatalog();
                  } else {
                    void handleSaveRuntime().then(workerSelection.refreshDirectory);
                  }
                }}
                loading={saving}
                disabled={showRuntimeSettings ? runtimeReadOnly : isReadOnlySettings}
              >
                {t('common.save')}
              </Button>
            </Space>
          </div>
        )}
      </HeaderActionsPortal>

      <div className={`settings-body${showWorkers ? ' settings-workers' : showObservability ? ' settings-observability' : ''}`}>
        <nav className="settings-subnav">
          {sections.map(({ key, titleKey }) => (
            <button
              type="button"
              key={key}
              className={`settings-subnav-item${activeSection === key ? ' active' : ''}`}
              aria-current={activeSection === key ? 'page' : undefined}
              onClick={() => {
                if (requestedSection === key) return;
                const nextParams = new URLSearchParams(searchParams);
                for (const param of ['job', 'worker', 'view', 'focus']) {
                  nextParams.delete(param);
                }
                nextParams.set('section', key);
                setSearchParams(nextParams);
              }}
            >
              {t(titleKey)}
            </button>
          ))}
        </nav>

        <div className="settings-content">
          <div className="settings-section-header">
            <h1>{t(sectionMeta.titleKey)}</h1>
            {!showWorkers && <p>{t(sectionMeta.descKey)}</p>}
          </div>

          {!loading && initialValues && (
            <Form
              form={form}
              initialValues={initialValues}
              component={false}
              disabled={isReadOnlySettings}
            >
              {showRuntimeSettings && (
                <RuntimeSettingsSection
                  readOnly={runtimeReadOnly}
                  saving={saving}
                  savedAgentConfiguration={savedAgentConfiguration}
                  codingAgentValue={codingAgentValue}
                  onCodingAgentChange={handleCodingAgentChange}
                  workerSelection={workerSelection}
                  commandAgent={commandAgent}
                  monacoTheme={monacoTheme}
                  onLoadAgentCommandDefaults={loadAgentCommandDefaults}
                  onLoadAgentSettingsDefaults={loadAgentSettingsDefaults}
                />
              )}

              {activeSection === 'catalog' && (
                <CatalogSettingsSection
                  scmProviderConfigs={scmProviderConfigs}
                  readOnly={isReadOnlySettings}
                  saving={saving}
                  onRepairCatalog={() => setRepairModalOpen(true)}
                />
              )}

              {activeSection === 'git' && (
                <GitSettingsSection
                  scmProviderConfigs={scmProviderConfigs}
                  scmProviderOptions={scmProviderOptions}
                  readOnly={isReadOnlySettings}
                  onEditProvider={(provider) => handleOpenProviderModal(provider)}
                  onDeleteProvider={(provider) => void openDeleteProviderModal(provider)}
                />
              )}
            </Form>
          )}

          {loading && (
            <div style={{ display: 'flex', flexDirection: 'column', gap: 10 }}>
              {[1, 2, 3].map((i) => (
                <div
                  key={i}
                  style={{
                    height: 44,
                    background: 'var(--surface)',
                    border: '1px solid var(--border)',
                    borderRadius: 6,
                    opacity: 0.5,
                  }}
                />
              ))}
            </div>
          )}

          {!loading && activeSection === 'api-keys' && (
            <ApiKeysSection readOnly={isReadOnlySettings} />
          )}

          {activeSection === 'background-jobs' && <SystemJobsSection />}

          {!loading && activeSection === 'user-activity' && (
            <SettingSection title={t('settingsPage.userActivitySectionTitle')} desc={t('settingsPage.userActivityToggleHint')}>
              <UserActivitySettingsSection />
            </SettingSection>
          )}

          {!loading && activeSection === 'cleanup-metrics' && (
            <ServerStateSection mode="settings" readOnly={isReadOnlySettings} />
          )}

          {showWorkers && !loading && (
            <>
              <WorkersTable selection={workerSelection} />
              {workerSelection.selectedWorker && (
                <WorkerDetails
                  worker={workerSelection.selectedWorker}
                  selection={workerSelection}
                  readOnly={isReadOnlySettings}
                  monacoTheme={monacoTheme}
                />
              )}
            </>
          )}

          {!loading && activeSection === 'mcp' && (
            <McpServersSection readOnly={isReadOnlyMcpSettings} />
          )}
        </div>
      </div>

      <RepairCatalogModal
        open={repairModalOpen}
        onClose={() => setRepairModalOpen(false)}
        onRepair={(mode) => void runRepair(mode)}
        loading={saving}
        readOnly={isReadOnlySettings}
      />
      <Modal
        title={editingProvider ? t('settingsPage.editScmProvider') : t('settingsPage.addScmProvider')}
        open={providerModalOpen}
        onCancel={() => {
          setProviderModalOpen(false);
          setEditingProvider(null);
          providerForm.resetFields();
        }}
        onOk={() => {
          void (async () => {
            try {
              const values = await providerForm.validateFields();
              await submitProvider(values);
            } catch {
              // validation error
            }
          })();
        }}
        okText={editingProvider ? t('common.save') : t('settingsPage.add')}
        okButtonProps={{ disabled: isReadOnlySettings }}
      >
        <Form form={providerForm} layout="vertical" disabled={isReadOnlySettings}>
          <Form.Item
            label={t('settingsPage.name')}
            name="name"
            rules={[{ required: true, message: t('settingsPage.enterProviderName') }]}
          >
            <Input placeholder="GitHub Enterprise" />
          </Form.Item>
          <Form.Item
            label={t('settingsPage.scmProvider')}
            name="scm_provider"
            rules={[{ required: true, message: t('settingsPage.selectScmProvider') }]}
          >
            <Select
              options={scmProviderOptions.map((provider) => ({
                value: provider.value,
                label: provider.label,
              }))}
              onChange={(value: string) => {
                const nextProvider = scmProviderOptions.find(
                  (provider) => provider.value === value,
                );
                providerForm.setFieldValue(
                  'api_base_url',
                  nextProvider?.default_api_base_url || '',
                );
              }}
            />
          </Form.Item>
          <Form.Item label={t('settingsPage.apiUrl')} name="api_base_url">
            <Input
              placeholder={selectedProviderTypeOption?.default_api_base_url || 'https://api.github.com'}
            />
          </Form.Item>
          <Form.Item label={t('settingsPage.scmUsername')} name="username">
            <Input placeholder="git-bot" />
          </Form.Item>
          <Form.Item label={t('settingsPage.apiToken')} name="api_token">
            <Input.Password
              placeholder={editingProvider?.token_masked ? t('settingsPage.savedToken') : t('settingsPage.apiToken')}
              visibilityToggle={!editingProvider}
            />
          </Form.Item>
        </Form>
      </Modal>
      <Modal
        title={t('settingsPage.deleteScmProvider')}
        open={Boolean(deleteProviderTarget)}
        onCancel={cancelDeleteProvider}
        onOk={() => void confirmDeleteProvider()}
        okText={t('common.delete')}
        okButtonProps={{ danger: true, loading: deleteProviderLoading, disabled: isReadOnlySettings }}
        cancelText={t('common.cancel')}
        confirmLoading={deleteProviderLoading}
      >
        <div style={{ display: 'flex', flexDirection: 'column', gap: 12 }}>
          <Text>
            {t('settingsPage.deleteScmProviderConfirm', { name: deleteProviderTarget?.name })}
          </Text>
          <Text type="warning">
            {t('settingsPage.deleteScmProviderWarning')}
          </Text>
          {deleteProviderUsage.projects.length > 0 && (
            <div>
              <Text strong>{t('settingsPage.projectsUsingProvider')}</Text>
              <ul style={{ margin: '6px 0 0 18px', padding: 0 }}>
                {deleteProviderUsage.projects.map((project) => (
                  <li key={project.id}>{project.name || project.id}</li>
                ))}
              </ul>
            </div>
          )}
          {deleteProviderUsage.catalog && <Text>{t('settingsPage.catalogUsesProvider')}</Text>}
          {!deleteProviderLoading &&
            deleteProviderUsage.projects.length === 0 &&
            !deleteProviderUsage.catalog && (
              <Text type="secondary">
                {t('settingsPage.noProviderUsage')}
              </Text>
            )}
        </div>
      </Modal>
      {/* configureMonacoThemes runs once at module load via the Editor's beforeMount prop. */}
    </div>
  );
}
