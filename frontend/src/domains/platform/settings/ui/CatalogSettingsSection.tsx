/**
 * CatalogSettingsSection — state-less блок Catalog Settings.
 * Дословный порт из pages/Settings.jsx (JSX-блок activeSection === 'Catalog Settings').
 */

import { Button, Form, Input, Select, Switch } from 'antd';
import { useTranslation } from 'react-i18next';
import type { ScmProviderConfig } from '../model';
import { SettingRow, SettingRowExpanded, SettingSection } from './SettingSection';

interface CatalogSettingsSectionProps {
  scmProviderConfigs: ScmProviderConfig[];
  readOnly: boolean;
  saving: boolean;
  onRepairCatalog: () => void;
}

export function CatalogSettingsSection({
  scmProviderConfigs,
  readOnly,
  saving,
  onRepairCatalog,
}: CatalogSettingsSectionProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <>
      <SettingSection title={t('settingsPage.repository')} desc={t('settingsPage.catalogRepoDesc')}>
        <SettingRow label={t('settingsPage.scmProvider')} required>
          <Form.Item
            name="catalog_scm_provider_id"
            rules={[{ required: true, message: t('settingsPage.selectScmProvider') }]}
            style={{ marginBottom: 0 }}
          >
            <Select
              style={{ width: 260 }}
              placeholder={t('settingsPage.selectProvider')}
              options={scmProviderConfigs.filter((provider) => provider.enabled === true).map((provider) => ({
                value: provider.id,
                label: provider.name,
              }))}
            />
          </Form.Item>
        </SettingRow>
        <SettingRowExpanded label={t('settingsPage.repositoryUrl')} hint={t('settingsPage.catalogRepoUrlHint')}>
          <Form.Item name="catalog_repo_url" noStyle>
            <Input placeholder="git@github.com:org/catalog.git" />
          </Form.Item>
        </SettingRowExpanded>
        <SettingRow label={t('settingsPage.defaultBranch')} hint={t('settingsPage.catalogBranchHint')}>
          <Form.Item name="catalog_default_branch" noStyle>
            <Input style={{ width: 180 }} placeholder="main" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settingsPage.verifyChecksum')} hint={t('settingsPage.verifyChecksumHint')}>
          <Form.Item name="catalog_verify_checksum" noStyle valuePropName="checked">
            <Switch checkedChildren={t('settingsPage.switchOn')} unCheckedChildren={t('settingsPage.switchOff')} />
          </Form.Item>
        </SettingRow>
      </SettingSection>
      <SettingSection title={t('settingsPage.catalogMaintenance')} desc={t('settingsPage.catalogMaintenanceDesc')} last>
        <div>
          <Button onClick={onRepairCatalog} loading={saving} disabled={readOnly}>
            {t('settingsPage.repairCatalog')}
          </Button>
        </div>
      </SettingSection>
    </>
  );
}
