/**
 * ActivityPresets — быстрые фильтры журнала: группа слева в строке инструментов таблицы.
 * Пресет один на выбор; повторный клик по активному снимает его.
 * Пресеты — кнопки-переключатели: с клавиатуры они выбираются Enter и пробелом,
 * а включённое состояние названо aria-pressed.
 */
import {
  CalendarOutlined,
  ExportOutlined,
  SafetyCertificateOutlined,
  WarningOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import { ACTIVITY_PRESETS, type ActivityPreset } from '../model';

function PresetIcon({ preset }: { preset: ActivityPreset }): JSX.Element | null {
  switch (preset) {
    case 'failedLogins':
      return <WarningOutlined />;
    case 'adminActions':
      return <SafetyCertificateOutlined />;
    case 'exports':
      return <ExportOutlined />;
    case 'scheduled':
      return <CalendarOutlined />;
    default:
      return null;
  }
}

interface ActivityPresetsProps {
  value: ActivityPreset | undefined;
  onChange: (preset: ActivityPreset | null) => void;
}

export function ActivityPresets({ value, onChange }: ActivityPresetsProps): JSX.Element {
  const { t } = useTranslation();
  return (
    <div className="activity-table-presets" data-testid={TESTIDS.userActivity.presets}>
      <span className="activity-table-toolbar-label">{t('activity.presets')}</span>
      {ACTIVITY_PRESETS.map((preset) => (
        <button
          key={preset}
          type="button"
          className="activity-preset"
          aria-pressed={value === preset}
          onClick={() => onChange(value === preset ? null : preset)}
          data-testid={TESTIDS.userActivity.preset(preset)}
        >
          <PresetIcon preset={preset} /> {t(`activity.preset.${preset}`)}
        </button>
      ))}
    </div>
  );
}
