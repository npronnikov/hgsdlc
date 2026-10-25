import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import i18n, { initI18n } from '../../../../shared/i18n';
import { CatalogSettingsSection } from './CatalogSettingsSection';

initI18n();
afterEach(async () => {
  cleanup();
  await i18n.changeLanguage('en');
});

describe('Catalog settings maintenance', () => {
  it('offers catalog repair inside the catalog section', () => {
    const onRepairCatalog = vi.fn();
    render(
      <Form>
        <CatalogSettingsSection
          scmProviderConfigs={[]}
          readOnly={false}
          saving={false}
          onRepairCatalog={onRepairCatalog}
        />
      </Form>,
    );

    const button = screen.getByRole('button', { name: 'Repair Catalog' });
    expect(button).toBeInTheDocument();
    fireEvent.click(button);
    expect(onRepairCatalog).toHaveBeenCalledOnce();
  });
});
