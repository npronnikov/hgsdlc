/**
 * UiSettingsSection — секция «UI Settings»: язык интерфейса (в перспективе —
 * тема/внешний вид). LanguageSwitcher перенесён сюда из шапки AppShell.
 *
 * Язык меняется немедленно через setLocale() внутри LanguageSwitcher (пишет
 * localStorage, меняет язык без reload) — поэтому секция не входит в форму
 * настроек и не требует кнопки Save.
 */

import { Form } from 'antd';
import { LanguageSwitcher } from '@shared/index';

export function UiSettingsSection(): JSX.Element {
  return (
    <Form layout="horizontal" labelCol={{ span: 6 }} wrapperCol={{ span: 18 }}>
      <Form.Item label="Interface language">
        <LanguageSwitcher />
      </Form.Item>
    </Form>
  );
}
