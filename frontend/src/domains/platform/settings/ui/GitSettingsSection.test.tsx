import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import i18n, { initI18n } from '../../../../shared/i18n';
import { GitSettingsSection } from './GitSettingsSection';

initI18n();
afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('en');
});

describe('Git settings technical identity', () => {
  it('creates an SCM provider from the providers section', () => {
    const onEditProvider = vi.fn();
    render(
      <Form>
        <GitSettingsSection
          scmProviderConfigs={[]}
          scmProviderOptions={[{ value: 'github', label: 'GitHub' }]}
          readOnly={false}
          onEditProvider={onEditProvider}
          onDeleteProvider={() => undefined}
        />
      </Form>,
    );

    const button = screen.getByRole('button', { name: 'New SCM provider' });
    expect(button.parentElement).toHaveTextContent('SCM Providers');
    fireEvent.click(button);
    expect(onEditProvider).toHaveBeenCalledWith(null);
  });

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
