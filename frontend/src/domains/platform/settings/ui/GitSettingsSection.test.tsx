import { cleanup, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it } from 'vitest';
import i18n, { initI18n } from '../../../../shared/i18n';
import { GitSettingsSection } from './GitSettingsSection';

initI18n();
afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('en');
});

describe('Git settings technical identity', () => {
  it.each([
    ['en', 'Name and email for Git', 'Git name', 'The system uses these details when working with Git. For commits created when a gate is passed, the author can be the technical user specified here or the login of a system user (configurable for each project). If the fields are empty, hgsdlc and hgsdlc@sdlc.com are used as the default values.'],
    ['ru', 'Имя и email для Git', 'Имя в Git', 'Система использует эти данные при работе с Git. В коммитах при прохождении гейта автором может быть указанный здесь технический пользователь или логин пользователя системы (можно настроить в конкретном проекте). Если поля пусты, в качестве значений используются hgsdlc и hgsdlc@sdlc.com.'],
  ])('shows technical role and Git name in %s', async (locale, title, name, description) => {
    await i18n.changeLanguage(locale);
    render(
      <Form>
        <GitSettingsSection
          scmProviderConfigs={[]}
          scmProviderOptions={[]}
          readOnly={false}
          onEditProvider={() => undefined}
          onDeleteProvider={() => undefined}
        />
      </Form>,
    );

    expect(screen.getByText(title)).toBeInTheDocument();
    expect(screen.getByText(name)).toBeInTheDocument();
    expect(screen.getByText(description)).toBeInTheDocument();
    expect(screen.getByPlaceholderText('hgsdlc@sdlc.com')).toBeInTheDocument();
  });
});
