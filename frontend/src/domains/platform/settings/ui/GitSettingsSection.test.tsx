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
    ['en', 'Git name', 'Name and email of the technical Git user. For gate approval commits, this user is always the committer and is also the author when technical authorship is selected or approval is automatic. These settings are also used by other local Git operations. If unset, the defaults are hgsdlc <hgsdlc@sdlc.com>.'],
    ['ru', 'Имя в Git', 'Имя и email технического Git-пользователя. В коммитах после одобрения гейта он всегда указан как committer, а при техническом или автоматическом одобрении — также как author. Эти данные используются и для других локальных Git-операций. Если значения не заданы, используется hgsdlc <hgsdlc@sdlc.com>.'],
  ])('shows technical role and Git name in %s', async (locale, name, description) => {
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

    expect(screen.getByText(name)).toBeInTheDocument();
    expect(screen.getByText(description)).toBeInTheDocument();
    expect(screen.getByPlaceholderText('hgsdlc@sdlc.com')).toBeInTheDocument();
  });
});
