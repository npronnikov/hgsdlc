/**
 * Runtime-переключатель версии UI (v1 ↔ v2).
 *
 * Общий компонент для обоих UI (frontend/ и frontend2/) — одинаковый исходник,
 * чтобы визуально и поведенчески вести себя идентично. Не использует props:
 *   - значение берёт из getUiVersion() (URL ?ver= → localStorage → DEFAULT);
 *   - смену делает setUiVersionAndReload() — location.replace с сохранением hash.
 *
 * Может монтироваться где угодно (AppShell-хедер, LoginPage) — самодостаточен.
 * AntD Segmented выбран как компактный и узнаваемый UI-элемент.
 *
 * Текст тултипа переведится через react-i18next (ключ version.switcherTooltip).
 */
import { Segmented, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  getUiVersion,
  setUiVersionAndReload,
  type UiVersion,
} from '@shared/uiVersion';

export function VersionSwitcher(): JSX.Element {
  const { t } = useTranslation();
  const current = getUiVersion();
  return (
    <Tooltip title={t('version.switcherTooltip')}>
      <Segmented
        size="small"
        value={current}
        onChange={(value) => setUiVersionAndReload(value as UiVersion)}
        options={[
          { label: 'v1', value: 'v1' },
          { label: 'v2', value: 'v2' },
        ]}
      />
    </Tooltip>
  );
}

export default VersionSwitcher;
