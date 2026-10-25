/**
 * GitSettingsSection — state-less блок Git Settings (SCM providers + Local Git).
 * Дословный порт из pages/Settings.jsx (JSX-блок activeSection === 'Git Settings').
 */

import { Button, Descriptions, Form, Input, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { ScmProviderConfig, ScmProviderOption } from '../model';
import { SettingRow, SettingSection } from './SettingSection';

interface GitSettingsSectionProps {
  scmProviderConfigs: ScmProviderConfig[];
  scmProviderOptions: ScmProviderOption[];
  readOnly: boolean;
  onEditProvider: (provider: ScmProviderConfig | null) => void;
  onDeleteProvider: (provider: ScmProviderConfig) => void;
}

export function GitSettingsSection({
  scmProviderConfigs,
  scmProviderOptions,
  readOnly,
  onEditProvider,
  onDeleteProvider,
}: GitSettingsSectionProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <>
      <SettingSection
        title={t('settingsPage.scmProviders')}
        desc={t('settingsPage.scmProvidersDesc')}
        extra={(
          <Button
            icon={<PlusOutlined />}
            aria-label={t('settingsPage.scmProviderCreateAction')}
            onClick={() => onEditProvider(null)}
            disabled={readOnly || scmProviderOptions.length === 0}
          >
            {t('settingsPage.scmProviderCreateAction')}
          </Button>
        )}
      >
        {scmProviderConfigs.length === 0 ? (
          <div className="card-muted">{t('settingsPage.noScmProviders')}</div>
        ) : (
          scmProviderConfigs.map((provider) => {
            const providerLabel =
              scmProviderOptions.find((option) => option.value === provider.scm_provider)?.label ||
              provider.scm_provider;
            return (
              <details
                key={provider.id}
                style={{
                  border: '1px solid var(--border)',
                  borderRadius: 6,
                  background: 'var(--surface)',
                  padding: '10px 12px',
                }}
              >
                <summary style={{ display: 'flex', alignItems: 'center', gap: 10, cursor: 'pointer' }}>
                  <span style={{ fontWeight: 600, minWidth: 0 }}>{provider.name}</span>
                  <Tag>{providerLabel}</Tag>
                  {provider.enabled !== true && <Tag color="warning">{t('settingsPage.scmProviderDisabled')}</Tag>}
                  <span
                    className="mono"
                    style={{
                      color: 'var(--text-muted)',
                      overflow: 'hidden',
                      textOverflow: 'ellipsis',
                      whiteSpace: 'nowrap',
                    }}
                  >
                    {provider.api_base_url || '—'}
                  </span>
                  <Space size={6} style={{ marginLeft: 'auto' }}>
                    <Button
                      size="small"
                      onClick={(event) => {
                        event.preventDefault();
                        onEditProvider(provider);
                      }}
                      disabled={readOnly}
                    >
                      {t('common.edit')}
                    </Button>
                    <Button
                      size="small"
                      danger
                      onClick={(event) => {
                        event.preventDefault();
                        onDeleteProvider(provider);
                      }}
                      disabled={readOnly}
                    >
                      {t('common.delete')}
                    </Button>
                  </Space>
                </summary>
                <Descriptions size="small" column={1} style={{ marginTop: 10 }}>
                  <Descriptions.Item label={t('settingsPage.apiUrl')}>
                    {provider.api_base_url || '—'}
                  </Descriptions.Item>
                  <Descriptions.Item label={t('settingsPage.scmUsername')}>
                    {provider.username || '—'}
                  </Descriptions.Item>
                  <Descriptions.Item label={t('settingsPage.apiToken')}>
                    {provider.token_masked ? '********' : '—'}
                  </Descriptions.Item>
                </Descriptions>
              </details>
            );
          })
        )}
      </SettingSection>

      <SettingSection title={t('settingsPage.localGit')} desc={t('settingsPage.localGitDesc')} last>
        <SettingRow label={t('settingsPage.gitName')}>
          <Form.Item name="local_git_username" noStyle>
            <Input style={{ width: 240 }} placeholder="hgsdlc" />
          </Form.Item>
        </SettingRow>
        <SettingRow label={t('settingsPage.email')}>
          <Form.Item name="local_git_email" noStyle>
            <Input style={{ width: 240 }} placeholder="hgsdlc@sdlc.com" />
          </Form.Item>
        </SettingRow>
      </SettingSection>
    </>
  );
}
