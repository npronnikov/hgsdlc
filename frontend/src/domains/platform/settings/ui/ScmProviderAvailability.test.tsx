import { cleanup, fireEvent, render, screen } from '@testing-library/react';
import { Form } from 'antd';
import { afterEach, describe, expect, it } from 'vitest';
import { CatalogSettingsSection } from './CatalogSettingsSection';

afterEach(cleanup);

describe('SCM provider availability', () => {
  it('offers only explicitly enabled saved connections in the catalog dropdown', async () => {
    render(
      <Form>
        <CatalogSettingsSection scmProviderConfigs={[
          { id: 'active', name: 'Active provider', scm_provider: 'github', enabled: true },
          { id: 'disabled', name: 'Disabled provider', scm_provider: 'gitea', enabled: false },
          { id: 'unspecified', name: 'Unspecified provider', scm_provider: 'bitbucket' },
        ]} readOnly={false} saving={false} onRepairCatalog={() => undefined} />
      </Form>,
    );
    fireEvent.mouseDown(screen.getByRole('combobox'));
    expect(await screen.findByText('Active provider')).toBeInTheDocument();
    expect(screen.queryByText('Disabled provider')).not.toBeInTheDocument();
    expect(screen.queryByText('Unspecified provider')).not.toBeInTheDocument();
  });
});
