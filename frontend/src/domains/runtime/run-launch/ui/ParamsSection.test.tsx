import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import i18next from 'i18next';
import { Form, type FormInstance, type UploadFile } from 'antd';
import { afterEach, describe, expect, it, vi } from 'vitest';
import type { UseRunLaunchResult } from '../hooks';
import { ParamsSection, userFilesValidator } from './ParamsSection';

const t = (key: string, options?: Record<string, unknown>): string =>
  i18next.t(key, options) as string;

function uploadFile(name: string, size = 8): UploadFile {
  return { uid: name, name, size };
}

function uploadedFile(name: string, bytes: Uint8Array<ArrayBuffer>): UploadFile {
  const originFileObj = Object.assign(new File([bytes], name), {
    uid: name,
    lastModifiedDate: new Date(),
  });
  return { uid: name, name, size: bytes.length, originFileObj };
}

const validate = (files: UploadFile[]): Promise<void> =>
  userFilesValidator(t).validator({}, files);

function renderSection() {
  const formRef: { current: FormInstance | null } = { current: null };
  function Probe(): JSX.Element {
    const [form] = Form.useForm();
    formRef.current = form;
    return (
      <Form form={form} layout="vertical">
        <ParamsSection
          vm={{
            form,
            requiredEnvVars: [],
            publishModeSelectOptions: [],
            publishModeValue: undefined,
            prModeEnabled: false,
          } as unknown as UseRunLaunchResult}
        />
      </Form>
    );
  }
  const rendered = render(<Probe />);
  return { ...rendered, form: () => formRef.current! };
}

describe('ParamsSection user_files', () => {
  afterEach(() => {
    vi.restoreAllMocks();
    // jsdom не реализует createObjectURL — убираем заглушку, поставленную тестом
    delete (URL as { createObjectURL?: unknown }).createObjectURL;
  });

  it('renders one request composer without attachment helper text', () => {
    const { container } = renderSection();

    expect(screen.getByText('Feature request')).toBeInTheDocument();
    expect(screen.queryByText('Attached files')).not.toBeInTheDocument();
    expect(screen.getByRole('button', { name: 'Attached files' })).toHaveTextContent('Attach');
    expect(screen.queryByText(/max 10 files/)).not.toBeInTheDocument();
    const input = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    expect(input.getAttribute('accept')).toBe('.md,.txt,.json,.xml,.xsd,.yaml,.yml,.docx,.doc,.xlsx,.xls');
    expect(input.multiple).toBe(true);

    const composer = container.querySelector<HTMLElement>('.run-launch-request-composer')!;
    expect(composer).toContainElement(screen.getByRole('textbox', { name: 'Feature request' }));
    expect(container.querySelector('.run-launch-request-composer-hint')).not.toBeInTheDocument();
  });

  it('shows an empty attachment count inside the composer', () => {
    const { container } = renderSection();

    const composer = container.querySelector<HTMLElement>('.run-launch-request-composer')!;
    expect(composer).toContainElement(screen.getByText('0/10'));
  });

  it('keeps the picked file in the form (beforeUpload false) without preview object URLs', async () => {
    const createObjectURL = vi.fn(() => 'blob:mock');
    Object.defineProperty(URL, 'createObjectURL', {
      configurable: true,
      writable: true,
      value: createObjectURL,
    });
    const { container, form } = renderSection();

    const input = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    Object.defineProperty(input, 'files', {
      value: [new File(['hello'], 'spec.md')],
      configurable: true,
    });
    fireEvent.change(input);

    await waitFor(() => expect(form().getFieldValue('user_files')).toEqual(
      [expect.objectContaining({ name: 'spec.md' })],
    ));
    expect(createObjectURL).not.toHaveBeenCalled();
  });

  it('shows selected files, total size, and removes a file through the chip action', async () => {
    const user = userEvent.setup();
    const { container, form } = renderSection();
    const file = new File(
      [new Uint8Array(1.5 * 1024 * 1024)],
      'requirements.md',
      { type: 'text/markdown' },
    );
    const input = container.querySelector<HTMLInputElement>('input[type="file"]')!;

    await user.upload(input, file);

    expect(await screen.findByText('requirements.md')).toBeInTheDocument();
    expect(screen.getByText('1/10 · 1.5 MB')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'Remove requirements.md' }));

    await waitFor(() => expect(form().getFieldValue('user_files')).toEqual([]));
    expect(screen.getByText('0/10')).toBeInTheDocument();
  });

  it('hides the source-run hint when no files were attached there', () => {
    renderSection();

    expect(screen.queryByText(/Attached in the source run:/)).not.toBeInTheDocument();
  });

  it('renders the source-run hint from prev_user_files with display names', async () => {
    const { form } = renderSection();

    await waitFor(() => form().setFieldsValue({
      prev_user_files: ['.hgsdlc/user_ctx/notes.txt'],
    }));

    expect(await screen.findByText(
      'Attached in the source run: notes.txt — re-attach the source files to include them in the new run',
    )).toBeInTheDocument();
  });

  it('rejects unsupported extensions', async () => {
    await expect(validate([uploadFile('tool.exe')]))
      .rejects.toThrow('Unsupported file type: tool.exe (allowed: md, txt, json, xml, xsd, yaml, yml, docx, doc, xlsx, xls)');
    await expect(validate([uploadFile('README')]))
      .rejects.toThrow('Unsupported file type: README (allowed: md, txt, json, xml, xsd, yaml, yml, docx, doc, xlsx, xls)');
    await expect(validate([uploadFile('data.xlsx.csv')]))
      .rejects.toThrow('Unsupported file type: data.xlsx.csv (allowed: md, txt, json, xml, xsd, yaml, yml, docx, doc, xlsx, xls)');
    await expect(validate([uploadFile('photo.png')]))
      .rejects.toThrow('Unsupported file type: photo.png (allowed: md, txt, json, xml, xsd, yaml, yml, docx, doc, xlsx, xls)');
  });

  it('rejects files over 5 MB', async () => {
    await expect(validate([uploadFile('big.docx', 6 * 1024 * 1024)]))
      .rejects.toThrow('File is too large: big.docx (max 5 MB)');
  });

  it('rejects an 11th file — fileList can exceed the cap since there is no maxCount', async () => {
    const files = Array.from({ length: 11 }, (_, index) => uploadFile(`part-${index}.md`));
    await expect(validate(files)).rejects.toThrow('No more than 10 files');
  });

  it('rejects duplicate names, including an NFC/NFD pair', async () => {
    await expect(validate([uploadFile('spec.md'), uploadFile('spec.md')]))
      .rejects.toThrow('Duplicate file name: spec.md');
    await expect(validate([uploadFile('café.md'), uploadFile('café.md')]))
      .rejects.toThrow('Duplicate file name: café.md');
  });

  it('rejects derived stored-name collisions the server would deduplicate on', async () => {
    await expect(validate([uploadFile('requirements.docx'), uploadFile('requirements.docx.md')]))
      .rejects.toThrow('Duplicate file name: requirements.docx.md');
    await expect(validate([uploadFile('report.DOCX'), uploadFile('report.docx.MD')]))
      .rejects.toThrow('Duplicate file name: report.docx.MD');
    await expect(validate([uploadFile('notes.doc'), uploadFile('notes.doc.md')]))
      .rejects.toThrow('Duplicate file name: notes.doc.md');
  });

  it('rejects a total above 10 MB and accepts files within all caps', async () => {
    await expect(validate([
      uploadFile('a.md', 5 * 1024 * 1024),
      uploadFile('b.md', 5 * 1024 * 1024),
      uploadFile('c.md', 1),
    ])).rejects.toThrow('Attached files must not exceed 10 MB in total');
    await expect(validate([
      uploadFile('spec.md', 2048),
      uploadFile('data.xlsx', 4096),
    ])).resolves.toBeUndefined();
  });

  it('rejects names the server refuses: leading dot, over 200 chars, separators, invisible chars', async () => {
    await expect(validate([uploadFile('.hidden.md')]))
      .rejects.toThrow('Invalid file name: .hidden.md');
    await expect(validate([uploadFile(`${'a'.repeat(198)}.md`)]))
      .rejects.toThrow('Invalid file name: aaaa');
    await expect(validate([uploadFile('a:b.md'), uploadFile('a\\b.md'), uploadFile('a\u200E.md')]))
      .rejects.toThrow('Invalid file name: a:b.md');
    await expect(validate([uploadFile(`${'a'.repeat(197)}.md`)]))
      .resolves.toBeUndefined();
  });

  it('rejects text-family content that is not valid UTF-8 (e.g. cp1251 notes.txt)', async () => {
    const cp1251 = new Uint8Array([0xef, 0xf2, 0xe8]);
    await expect(validate([uploadedFile('notes.txt', cp1251)]))
      .rejects.toThrow('notes.txt is not valid UTF-8 text; re-save the file in UTF-8 encoding');
    await expect(validate([uploadedFile('bad.xml', cp1251)]))
      .rejects.toThrow('bad.xml is not valid UTF-8 text; re-save the file in UTF-8 encoding');
  });

  it('accepts valid UTF-8 text family including a BOM', async () => {
    const bom = new Uint8Array([0xef, 0xbb, 0xbf, 0xd0, 0xbf, 0xd1, 0x80, 0xd0, 0xb8]);
    await expect(validate([
      uploadedFile('notes.txt', bom),
      uploadedFile('spec.md', new TextEncoder().encode('# spec')),
      uploadedFile('config.json', new TextEncoder().encode('{"a": 1}')),
      uploadedFile('data.xml', new TextEncoder().encode('<root/>')),
      uploadedFile('schema.xsd', new TextEncoder().encode('<xs:schema/>')),
      uploadedFile('pipeline.yaml', new TextEncoder().encode('steps:\n  - run\n')),
      uploadedFile('compose.yml', new TextEncoder().encode("version: '3'\n")),
    ])).resolves.toBeUndefined();
  });

  it('rejects office files with the wrong container magic, including 0-byte and renamed files', async () => {
    const notOffice = 'report.docx is not a valid doc/docx/xls/xlsx file (empty or renamed files are rejected)';
    await expect(validate([uploadedFile('report.docx', new Uint8Array([]))]))
      .rejects.toThrow(notOffice);
    await expect(validate([uploadedFile('report.docx', new TextEncoder().encode('not a zip'))]))
      .rejects.toThrow(notOffice);
    const zip = new Uint8Array([0x50, 0x4b, 0x03, 0x04, 0x00]);
    const ole2 = new Uint8Array([0xd0, 0xcf, 0x11, 0xe0, 0xa1, 0xb1, 0x1a, 0xe1, 0x00]);
    await expect(validate([
      uploadedFile('report.docx', zip),
      uploadedFile('data.xlsx', zip),
      uploadedFile('notes.doc', ole2),
      uploadedFile('table.xls', ole2),
    ])).resolves.toBeUndefined();
    await expect(validate([uploadedFile('notes.doc', zip)]))
      .rejects.toThrow('notes.doc is not a valid doc/docx/xls/xlsx file (empty or renamed files are rejected)');
    await expect(validate([uploadedFile('table.xls', zip)]))
      .rejects.toThrow('table.xls is not a valid doc/docx/xls/xlsx file (empty or renamed files are rejected)');
    await expect(validate([uploadedFile('report.docx', ole2)]))
      .rejects.toThrow('report.docx is not a valid doc/docx/xls/xlsx file (empty or renamed files are rejected)');
  });

  it('shows the content error inline on the upload field instead of a submit-time toast', async () => {
    const { container, form } = renderSection();
    const input = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    Object.defineProperty(input, 'files', {
      value: [new File([new Uint8Array([0xef, 0xf2])], 'notes.txt')],
      configurable: true,
    });
    fireEvent.change(input);

    expect(await screen.findByText(
      'notes.txt is not valid UTF-8 text; re-save the file in UTF-8 encoding',
    )).toBeInTheDocument();
    await waitFor(() => {
      expect(container.querySelector('.run-launch-request-composer-item'))
        .toHaveClass('ant-form-item-with-help');
      expect(container.querySelector('.ant-form-item-explain-error')).toHaveTextContent(
        'notes.txt is not valid UTF-8 text',
      );
    });
    const uploadButton = screen.getByRole('button', { name: 'Attached files' });
    expect(uploadButton).toHaveAttribute('aria-invalid', 'true');
    expect(uploadButton).toHaveAttribute('aria-describedby', 'user_files_help');
    expect(container.querySelector('#user_files_help')).toHaveTextContent(
      'notes.txt is not valid UTF-8 text',
    );
    expect(form().getFieldValue('user_files')).toEqual([
      expect.objectContaining({ name: 'notes.txt' }),
    ]);
  });

  it('links required feature request validation to the textarea', async () => {
    const { container, form } = renderSection();

    await expect(form().validateFields(['feature_request'])).rejects.toBeDefined();

    const textarea = screen.getByRole('textbox', { name: 'Feature request' });
    expect(textarea).toHaveAttribute('aria-invalid', 'true');
    expect(textarea).toHaveAttribute('aria-describedby', 'feature_request_help');
    expect(container.querySelector('#feature_request_help')).toHaveTextContent(
      'Describe feature request',
    );
    await waitFor(() => {
      expect(container.querySelector('.ant-form-item-explain-error')).toHaveTextContent(
        'Describe feature request',
      );
    });
  });
});
