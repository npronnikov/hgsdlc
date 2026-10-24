/**
 * SettingsPage — thin composer для platform/settings.
 * Дословный порт render-части из pages/Settings.jsx (function Settings → return (...)).
 *
 * Состояние — в useSettings. UI-секции state-less: RuntimeSettingsSection,
 * CatalogSettingsSection, GitSettingsSection, ApiKeysSection,
 * WebhooksSection.
 */

import { useEffect, useMemo, useState } from 'react';
import { Button, Form, Input, Modal, Select, Space, Typography } from 'antd';
import { useSearchParams } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import {
  canEditSettings,
  canOpenTeamSettings,
  getMonacoThemeName,
  canEditMcpSettings,
  isAdmin,
  useAuth,
  useThemeMode,
} from '@shared/index';
import { useSettings } from '../hooks';
import { SETTINGS_SECTIONS } from '../lib';
import type { ProviderFormValues, SettingsFormValues } from '../model';
import { ApiKeysSection } from './ApiKeysSection';
import { CatalogSettingsSection } from './CatalogSettingsSection';
import { GitSettingsSection } from './GitSettingsSection';
import { McpServersSection } from './McpServersSection';
import { RepairCatalogModal } from './RepairCatalogModal';
import { RuntimeSettingsSection } from './RuntimeSettingsSection';
import { WebhooksSettingsSection } from './WebhooksSettingsSection';
import { ServerStateSection } from './ServerStateSection';
import { ExternalGatesSection } from './ExternalGatesSection';

const { Text } = Typography;

type ActiveSection =
  | 'Runtime Settings'
  | 'Catalog Settings'
  | 'Git Settings'
  | 'MCP Servers'
  | 'API Keys Settings'
  | 'Webhooks Settings'
  | 'Server State'
  | 'External Gates';

export function SettingsPage(): JSX.Element {
  const { t } = useTranslation();
  const [searchParams] = useSearchParams();
  const gitSectionRequested = searchParams.get('section') === 'git';
  const { user } = useAuth();
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);
  // Внешние гейты — командная настройка: ADMIN видит их вместе со всеми вкладками
  // (и фильтр по командам внутри), FLOW_CONFIGURATOR и PRODUCT_OWNER — только эту
  // вкладку; у PRODUCT_OWNER команда предвыбрана (фильтр не показывается).
  const canManageExternalGates = canOpenTeamSettings(user);
  const externalGatesOnly = canManageExternalGates && !isAdmin(user);
  // «Журнал сервера» — нижний блок вкладки «Состояние сервера», платформенный
  // ADMIN-only (бэкенд: requireLogsView): не-админам блок не показываем.
  const canViewAppLogs = isAdmin(user);
  const [activeSection, setActiveSection] = useState<ActiveSection>(
    () => (externalGatesOnly ? 'External Gates' : gitSectionRequested ? 'Git Settings' : 'Runtime Settings'),
  );
  useEffect(() => {
    if (gitSectionRequested && !externalGatesOnly) setActiveSection('Git Settings');
  }, [gitSectionRequested, externalGatesOnly]);
  const [form] = Form.useForm<SettingsFormValues>();
  const [providerForm] = Form.useForm<ProviderFormValues>();
  const [apiKeyCreateOpen, setApiKeyCreateOpen] = useState(false);
  const isReadOnlySettings = !canEditSettings(user);
  const isReadOnlyMcpSettings = !canEditMcpSettings(user);
  const sections = useMemo(() => {
    if (externalGatesOnly) {
      return [{ key: 'External Gates', titleKey: 'settingsPage.sectionExternalGates', descKey: 'settingsPage.sectionExternalGatesDesc' }];
    }
    // External Gates в SETTINGS_SECTIONS стоит перед Server State; без права — вырезаем
    return SETTINGS_SECTIONS.filter((s) => s.key !== 'External Gates' || canManageExternalGates);
  }, [canManageExternalGates, externalGatesOnly]);
  const effectiveSection = sections.some((s) => s.key === activeSection) ? activeSection : (sections[0]?.key as ActiveSection);
  const sectionMeta = sections.find((s) => s.key === effectiveSection);

  const settings = useSettings(isReadOnlySettings);
  const {
    loading,
    saving,
    initialValues,
    scmProviderOptions,
    scmProviderConfigs,
    acpStatus,
    codingAgentValue,
    agentSettingsDefaults,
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

  const isFormSection =
    activeSection === 'Runtime Settings' ||
    activeSection === 'Catalog Settings' ||
    activeSection === 'Git Settings';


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
              {activeSection === 'Catalog Settings' && (
                <Button
                  onClick={() => setRepairModalOpen(true)}
                  loading={saving}
                  disabled={isReadOnlySettings}
                >
                  {t('settingsPage.repairCatalog')}
                </Button>
              )}
              {activeSection === 'Git Settings' && (
                <Button
                  onClick={() => handleOpenProviderModal(null)}
                  disabled={isReadOnlySettings || scmProviderOptions.length === 0}
                >
                  {t('settingsPage.addScmProvider')}
                </Button>
              )}
              <Button
                type="primary"
                onClick={() => {
                  if (activeSection === 'Catalog Settings' || activeSection === 'Git Settings') {
                    void handleSaveCatalog();
                  } else {
                    void handleSaveRuntime();
                  }
                }}
                loading={saving}
                disabled={isReadOnlySettings}
              >
                {t('common.save')}
              </Button>
            </Space>
          </div>
        )}
        {activeSection === 'API Keys Settings' && (
          <div className="page-header page-header-controls">
            <Button
              type="primary"
              onClick={() => setApiKeyCreateOpen(true)}
              disabled={isReadOnlySettings}
            >
              {t('settingsPage.generateApiKey')}
            </Button>
          </div>
        )}
      </HeaderActionsPortal>

      <div className="settings-body">
        <nav className="settings-subnav">
          {sections.map(({ key, titleKey }) => (
            <div
              key={key}
              className={`settings-subnav-item${effectiveSection === key ? ' active' : ''}`}
              onClick={() => setActiveSection(key as ActiveSection)}
            >
              {t(titleKey)}
            </div>
          ))}
        </nav>

        <div className="settings-content">
          <div className="settings-section-header">
            <h1>{sectionMeta ? t(sectionMeta.titleKey) : activeSection}</h1>
            {sectionMeta && <p>{t(sectionMeta.descKey)}</p>}
          </div>

          {!loading && initialValues && (
            <Form
              form={form}
              initialValues={initialValues}
              component={false}
              disabled={isReadOnlySettings}
            >
              {activeSection === 'Runtime Settings' && (
                <RuntimeSettingsSection
                  readOnly={isReadOnlySettings}
                  codingAgentValue={codingAgentValue}
                  onCodingAgentChange={handleCodingAgentChange}
                  acpStatus={acpStatus}
                  agentSettingsDefaults={agentSettingsDefaults}
                  monacoTheme={monacoTheme}
                  onLoadAgentCommandDefaults={loadAgentCommandDefaults}
                  onLoadAgentSettingsDefaults={loadAgentSettingsDefaults}
                />
              )}

              {activeSection === 'Catalog Settings' && (
                <CatalogSettingsSection scmProviderConfigs={scmProviderConfigs} />
              )}

              {activeSection === 'Git Settings' && (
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

          {!isFormSection && !loading && activeSection === 'API Keys Settings' && (
            <ApiKeysSection
              readOnly={isReadOnlySettings}
              createOpen={apiKeyCreateOpen}
              onCloseCreate={() => setApiKeyCreateOpen(false)}
            />
          )}

          {!isFormSection && !loading && activeSection === 'Server State' && (
            <ServerStateSection
              readOnly={isReadOnlySettings}
              showAppLogs={canViewAppLogs}
              monacoTheme={monacoTheme}
            />
          )}

          {!isFormSection && effectiveSection === 'External Gates' && (
            <ExternalGatesSection readOnly={!canManageExternalGates} />
          )}

          {!isFormSection && !loading && activeSection === 'Webhooks Settings' && (
            <WebhooksSettingsSection readOnly={isReadOnlySettings} />
          )}

          {!isFormSection && !loading && activeSection === 'MCP Servers' && (
            <McpServersSection readOnly={isReadOnlyMcpSettings} />
          )}

          {!isFormSection &&
            !loading &&
            activeSection !== 'API Keys Settings' &&
            activeSection !== 'Server State' &&
            activeSection !== 'Webhooks Settings' &&
            activeSection !== 'MCP Servers' &&
            activeSection !== 'External Gates' && (
              <div className="settings-stub">
                {t('settingsPage.sectionComingSoon', {
                  section: sectionMeta ? t(sectionMeta.titleKey) : activeSection,
                })}
              </div>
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
