/**
 * Runtime-переключатель версии UI (v1 ↔ v2).
 *
 * Параллельная реализация к frontend2/src/shared/ui/VersionSwitcher.tsx:
 * визуально и поведенчески (getUiVersion / setUiVersionAndReload) компоненты
 * идентичны, но локализация тултипа расходится — здесь текст захардкожен
 * по-русски, во v2 берётся из react-i18next (ключ version.switcherTooltip).
 * Не использует props:
 *   - значение берёт из getUiVersion() (URL ?ver= → localStorage → DEFAULT);
 *   - смену делает setUiVersionAndReload() — location.replace с сохранением hash.
 *
 * Может монтироваться где угодно (AppShell-хедер, LoginPage) — самодостаточен.
 * AntD Segmented выбран как компактный и узнаваемый UI-элемент.
 */
import { Segmented, Tooltip } from 'antd';
import { getUiVersion, setUiVersionAndReload } from '../uiVersion.js';

export function VersionSwitcher() {
  const current = getUiVersion();
  return (
    <Tooltip title="Переключить версию интерфейса (перезагрузит страницу)">
      <Segmented
        size="small"
        value={current}
        onChange={(value) => setUiVersionAndReload(value)}
        options={[
          { label: 'v1', value: 'v1' },
          { label: 'v2', value: 'v2' },
        ]}
      />
    </Tooltip>
  );
}

export default VersionSwitcher;
