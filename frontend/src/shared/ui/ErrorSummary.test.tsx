import { describe, expect, it } from 'vitest';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { Form, Input } from 'antd';
import type { FormInstance } from 'antd';

import { ApiRequestError } from '@shared/api/request';
import { ErrorSummary } from './ErrorSummary';
import { createFieldFeedback, pointerToSegments } from '@shared/lib/formErrors';

function longError(index: number): string {
  const reason = `reason number ${index} explains in great detail why the submitted value was rejected by the storage constraint`;
  return `Field ${index}: ${reason}`;
}

describe('ErrorSummary', () => {
  it('shows all 12 long errors fully after expanding (no irreversible truncation)', async () => {
    const user = userEvent.setup();
    const errors = Array.from({ length: 12 }, (_, i) => longError(i + 1));
    const error = new ApiRequestError('validation_error: many', 'validation_error', errors, 400);

    render(<ErrorSummary error={error} fallback="Failed to save" />);

    // до раскрытия видно только maxVisible (по умолчанию 5)
    expect(screen.getByRole('list').children).toHaveLength(5);
    expect(screen.queryByText(errors[11] as string)).not.toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: /show all \(12\)/i }));

    expect(screen.getByRole('list').children).toHaveLength(12);
    // полная длина каждой причины доступна для чтения — без «…»
    for (const text of errors) {
      expect(screen.getByText(text)).toBeInTheDocument();
      expect(text.length).toBeGreaterThan(100);
    }
  });

  it('announces explicit backend truncation', () => {
    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'required', location: 'body', path: '/name' },
    ], { violations_truncated: true });

    render(<ErrorSummary error={error} />);

    expect(screen.getByText('The server truncated the list of messages.')).toBeInTheDocument();
  });

  it('renders nothing when the error carries no diagnostics', () => {
    const { container } = render(<ErrorSummary error={null} />);
    expect(container).toBeEmptyDOMElement();
  });
});

interface HarnessProps {
  onReady: (form: FormInstance) => void;
}

function TestForm({ onReady }: HarnessProps) {
  const [form] = Form.useForm();
  onReady(form);
  return (
    <Form form={form} initialValues={{ name: 'ok', repositories: [{ repo_url: 'a' }, { repo_url: 'b' }] }}>
      <Form.Item name="name" label="Name">
        <Input />
      </Form.Item>
      <Form.Item name={['repositories', 1, 'repo_url']} label="Repo URL">
        <Input />
      </Form.Item>
    </Form>
  );
}

describe('createFieldFeedback (AntD adapter)', () => {
  it('maps body violations onto fields and keeps unknown paths for the summary', async () => {
    let form!: FormInstance;
    render(<TestForm onReady={(f) => { form = f; }} />);
    const feedback = createFieldFeedback(form);

    const error = new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'max_length', location: 'body', path: '/name', params: { max: 1, unit: 'characters' } },
      { code: 'invalid_format', location: 'body', path: '/repositories/1/repo_url' },
      { code: 'duplicate', location: 'body', path: '/deeply/unknown/field' },
      { code: 'required', location: 'header', path: '/Idempotency-Key' },
    ]);

    feedback.apply(error);
    render(<ErrorSummary error={error} />);
    await waitFor(() => {
      expect(form.getFieldError('name')).toEqual(['Name: maximum 1 character']);
      expect(form.getFieldError(['repositories', 1, 'repo_url']))
        .toEqual(['Repositories › row 2 › Repository URL: has an invalid format']);
    });
    // Неизвестный path и header остаются в реальной сводке, а не в неиспользуемом return value.
    expect(screen.getByRole('alert')).toHaveTextContent('deeply › unknown › field: already exists');
    expect(screen.getByRole('alert')).toHaveTextContent('header Idempotency-Key: is required');
  });

  it('stacks several violations of the same field into one field error list', async () => {
    let form!: FormInstance;
    render(<TestForm onReady={(f) => { form = f; }} />);
    const feedback = createFieldFeedback(form);

    feedback.apply(new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'required', location: 'body', path: '/name' },
      { code: 'invalid_format', location: 'body', path: '/name' },
    ]));

    await waitFor(() => {
      expect(screen.getByText('Name: is required')).toBeInTheDocument();
      expect(screen.getByText('Name: has an invalid format')).toBeInTheDocument();
    });
  });

  it.each([
    { path: ['name'], cleared: 'Name: is required', kept: 'Repositories › row 2 › Repository URL: has an invalid format' },
    { path: ['repositories'], cleared: 'Repositories › row 2 › Repository URL: has an invalid format', kept: 'Name: is required' },
  ])('clears only its own errors under $path', async ({ path, cleared, kept }) => {
    let form!: FormInstance;
    render(<TestForm onReady={(f) => { form = f; }} />);
    const feedback = createFieldFeedback(form);

    feedback.apply(new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'required', location: 'body', path: '/name' },
      { code: 'invalid_format', location: 'body', path: '/repositories/1/repo_url' },
    ]));
    await waitFor(() => {
      expect(screen.getByText('Name: is required')).toBeInTheDocument();
    });

    feedback.clear(path);

    await waitFor(() => {
      expect(screen.queryByText(cleared)).not.toBeInTheDocument();
      expect(screen.getByText(kept)).toBeInTheDocument();
    });
  });

  it('replaces the previous server error set on a new response', async () => {
    let form!: FormInstance;
    render(<TestForm onReady={(f) => { form = f; }} />);
    const feedback = createFieldFeedback(form);

    feedback.apply(new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'required', location: 'body', path: '/name' },
    ]));
    await waitFor(() => expect(screen.getByText('Name: is required')).toBeInTheDocument());

    feedback.apply(new ApiRequestError('v', 'validation_error', [], 400, [
      { code: 'invalid_format', location: 'body', path: '/name' },
    ]));

    await waitFor(() => {
      expect(screen.queryByText('Name: is required')).not.toBeInTheDocument();
      expect(screen.getByText('Name: has an invalid format')).toBeInTheDocument();
    });
  });

  it('converts JSON pointers to AntD name paths with unescaping', () => {
    expect(pointerToSegments('/repositories/1/repo_url')).toEqual(['repositories', 1, 'repo_url']);
    expect(pointerToSegments('/a~1b')).toEqual(['a/b']);
    expect(pointerToSegments('')).toBeNull();
    expect(pointerToSegments('/')).toBeNull();
  });
});
