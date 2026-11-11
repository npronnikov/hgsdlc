import { useState } from 'react';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import i18n from 'i18next';
import { JenkinsRequestParametersEditor } from './JenkinsRequestParametersEditor';
import { parse } from 'yaml';

const initial = 'connection: {}\njob:\n  path: build\n';
const changed = vi.fn();
function Editor() {
  const [value, setValue] = useState(initial);
  const [invalid, setInvalid] = useState(false);
  return <><textarea aria-label="YAML" value={value} onChange={e => setValue(e.target.value)} />
    <JenkinsRequestParametersEditor value={value} onChange={next => { setValue(next); changed(next); }}
      onValidityChange={setInvalid} /><button disabled={invalid}>Save</button></>;
}

beforeEach(async () => { await i18n.changeLanguage('en'); changed.mockClear(); });
describe('Jenkins request parameter editor', () => {
  it('supports free names, placeholders and variable help under the value', async () => {
    render(<Editor />);
    fireEvent.click(screen.getByText('Add parameter'));
    await waitFor(() => expect(screen.getByText('Save')).toBeDisabled());
    fireEvent.change(screen.getByLabelText('Parameter name 1'), { target: { value: 'ANY_CUSTOM_NAME' } });
    fireEvent.change(screen.getByLabelText('Value 1'), { target: { value: 'build-${run.id}' } });
    expect(parse(changed.mock.calls.at(-1)![0]).request.parameters)
      .toEqual([{ name: 'ANY_CUSTOM_NAME', value: 'build-${run.id}', in: 'body' }]);
    const details = screen.getByText('Available variables').closest('details');
    expect(details).not.toBeNull();
    expect(details?.parentElement).toContainElement(screen.getByLabelText('Value 1'));
    expect(details).toHaveTextContent('${run.id}');
    expect(details).toHaveTextContent('${env.NAME}');
    expect(details).not.toHaveTextContent('repositories');
    await waitFor(() => expect(screen.getByText('Save')).toBeEnabled());
    fireEvent.click(screen.getByLabelText('Delete 1'));
    expect(parse(changed.mock.calls.at(-1)![0]).request).toBeUndefined();
  });

  it('retains the last rows for invalid YAML and blocks stale submission', async () => {
    render(<Editor />);
    fireEvent.click(screen.getByText('Add parameter'));
    fireEvent.change(screen.getByLabelText('Parameter name 1'), { target: { value: 'CUSTOM' } });
    fireEvent.change(screen.getByLabelText('YAML'), { target: { value: 'job: [' } });
    await waitFor(() => expect(screen.getByText('Save')).toBeDisabled());
    expect(screen.getByLabelText('Parameter name 1')).toHaveValue('CUSTOM');
    expect(screen.getByLabelText('Parameter name 1')).toBeDisabled();
    expect(screen.getByLabelText('YAML')).toHaveValue('job: [');
  });
});
