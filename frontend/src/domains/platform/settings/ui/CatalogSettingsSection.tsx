/**
 * CatalogSettingsSection — state-less блок Catalog Settings.
 * Дословный порт из pages/Settings.jsx (JSX-блок activeSection === 'Catalog Settings').
 */

import { Form, Input, Select, Switch } from 'antd';
import type { ScmProviderConfig } from '../model';
import { SettingRow, SettingRowExpanded, SettingSection } from './SettingSection';

interface CatalogSettingsSectionProps {
  scmProviderConfigs: ScmProviderConfig[];
}

export function CatalogSettingsSection({
  scmProviderConfigs,
}: CatalogSettingsSectionProps): JSX.Element {
  return (
    <SettingSection title="Repository" desc="Remote git repository used for catalog synchronization." last>
      <SettingRow label="SCM provider" required>
        <Form.Item
          name="catalog_scm_provider_id"
          rules={[{ required: true, message: 'Select SCM provider' }]}
          style={{ marginBottom: 0 }}
        >
          <Select
            style={{ width: 260 }}
            placeholder="Select provider"
            options={scmProviderConfigs.map((provider) => ({
              value: provider.id,
              label: provider.name,
            }))}
          />
        </Form.Item>
      </SettingRow>
      <SettingRowExpanded label="Repository URL" hint="Remote git repository that stores published catalog versions">
        <Form.Item name="catalog_repo_url" noStyle>
          <Input placeholder="git@github.com:org/catalog.git" />
        </Form.Item>
      </SettingRowExpanded>
      <SettingRow label="Default branch" hint="Branch used for catalog synchronization and publication">
        <Form.Item name="catalog_default_branch" noStyle>
          <Input style={{ width: 180 }} placeholder="main" />
        </Form.Item>
      </SettingRow>
      <SettingRow label="Verify checksum" hint="If off, checksum mismatches are ignored during catalog repair">
        <Form.Item name="catalog_verify_checksum" noStyle valuePropName="checked">
          <Switch checkedChildren="On" unCheckedChildren="Off" />
        </Form.Item>
      </SettingRow>
    </SettingSection>
  );
}
