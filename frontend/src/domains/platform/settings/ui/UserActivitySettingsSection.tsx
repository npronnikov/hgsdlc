/**
 * UserActivitySettingsSection — включение типов журнала действий и срок хранения
 * на каждый тип; раздел видит и меняет только администратор. Дефолты приходят из
 * application.yml; значения из system_settings помечены «переопределено». Изменения
 * применяются сразу и сами попадают в журнал. Обязательный тип (mandatory) задан
 * конфигурацией: срок такого типа и переключатель включённого заблокированы,
 * а подсказка объясняет почему.
 */
import { useState } from 'react';
import { InputNumber, Space, Switch, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { SettingRow } from '@shared/ui/SettingRow';
import {
  ACTIVITY_CATEGORY_KEYS,
  activityCategoryLabel,
  activityCategoryLock,
  type ActivityCategorySettings,
} from '@domains/activity';
import { useUserActivitySettings } from '../hooks';

const MIN_RETENTION_DAYS = 1;
const MAX_RETENTION_DAYS = 3650;

export function UserActivitySettingsSection(): JSX.Element {
  const { t } = useTranslation();
  const { items, savingKey, update } = useUserActivitySettings();
  // черновик срока: уходит на сервер при потере фокуса, а не на каждый ввод цифры
  const [retentionDraft, setRetentionDraft] = useState<Record<string, number | null | undefined>>({});

  const commitRetention = (item: ActivityCategorySettings): void => {
    const value = retentionDraft[item.key];
    setRetentionDraft((prev) => ({ ...prev, [item.key]: undefined }));
    if (typeof value === 'number' && value >= MIN_RETENTION_DAYS && value <= MAX_RETENTION_DAYS
      && value !== item.retention_days) {
      void update(item, { retention_days: value });
    }
  };

  return (
    <div className="user-activity-settings">
      {ACTIVITY_CATEGORY_KEYS.map((key) => {
        const item = items.find((entry) => entry.key === key);
        if (!item) return null;
        const overridden = Boolean(item.enabled_overridden || item.retention_overridden);
        // запись этого типа ещё не реализована: переключатель не обещает того, чего не будет
        const pending = item.capture_available === false;
        // обязательный тип заблокирован конфигурацией: подсказка объясняет, почему поля не меняются
        const mandatory = item.mandatory === true;
        // что именно заблокировано: тип без захвата — оба поля; обязательный — срок и включённый переключатель
        const lock = activityCategoryLock(item);
        return (
          <div key={key} data-testid={TESTIDS.settings.userActivityRow}>
            <SettingRow
              label={activityCategoryLabel(key, t)}
              hint={pending
                ? t('settingsPage.userActivityCapturePending')
                : mandatory
                  ? t('settingsPage.userActivityMandatoryHint')
                  : t('settingsPage.userActivityDefaultHint', {
                    key,
                    state: item.default_enabled ? t('settingsPage.userActivityDefaultOn') : t('settingsPage.userActivityDefaultOff'),
                    days: item.default_retention_days ?? 0,
                  })}
            >
              <Space size={10}>
                <Tag color={overridden ? 'processing' : 'default'}>
                  {overridden ? t('settingsPage.userActivityOverriddenTag') : t('settingsPage.userActivityDefaultTag')}
                </Tag>
                <InputNumber
                  min={MIN_RETENTION_DAYS}
                  max={MAX_RETENTION_DAYS}
                  precision={0}
                  style={{ width: 160 }}
                  value={retentionDraft[item.key] ?? item.retention_days}
                  disabled={savingKey === key || lock.retention}
                  onChange={(value) => setRetentionDraft((prev) => ({ ...prev, [item.key]: value }))}
                  onBlur={() => commitRetention(item)}
                  onPressEnter={() => commitRetention(item)}
                  addonAfter={t('settingsPage.userActivityRetentionDays')}
                  title={t('settingsPage.userActivityRetentionHint')}
                  data-testid={TESTIDS.settings.userActivityRetention}
                />
                <Switch
                  checked={Boolean(item.enabled)}
                  disabled={savingKey === key || lock.enabled}
                  loading={savingKey === key}
                  checkedChildren={t('settingsPage.switchOn')}
                  unCheckedChildren={t('settingsPage.switchOff')}
                  onChange={(checked) => void update(item, { enabled: checked })}
                  data-testid={TESTIDS.settings.userActivitySwitch}
                />
              </Space>
            </SettingRow>
          </div>
        );
      })}
    </div>
  );
}
