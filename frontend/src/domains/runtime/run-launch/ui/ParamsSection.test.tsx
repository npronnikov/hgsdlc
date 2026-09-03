import { fireEvent, render, screen, waitFor } from '@testing-library/react';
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
            outboundHooks: [],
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

  it('renders the EN label and hint with the lossy conversion note', () => {
    const { container } = renderSection();

    expect(screen.getByText('Attached files')).toBeInTheDocument();
    expect(screen.getByText(
      'md, txt, docx, xlsx; up to 10 files, 5 MB each, 10 MB total; docx/xlsx are converted to plain text',
    )).toBeInTheDocument();
    const input = container.querySelector<HTMLInputElement>('input[type="file"]')!;
    expect(input.getAttribute('accept')).toBe('.md,.txt,.docx,.xlsx');
    expect(input.multiple).toBe(true);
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
      'Attached in the source run: notes.txt — re-attach them to include in the new run',
    )).toBeInTheDocument();
  });

  it('rejects unsupported extensions', async () => {
    await expect(validate([uploadFile('tool.exe')]))
      .rejects.toThrow('Unsupported file type: tool.exe (allowed: md, txt, docx, xlsx)');
    await expect(validate([uploadFile('README')]))
      .rejects.toThrow('Unsupported file type: README (allowed: md, txt, docx, xlsx)');
    await expect(validate([uploadFile('data.xlsx.csv')]))
      .rejects.toThrow('Unsupported file type: data.xlsx.csv (allowed: md, txt, docx, xlsx)');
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
    await expect(validate([uploadFile('requirements.docx'), uploadFile('requirements.docx.txt')]))
      .rejects.toThrow('Duplicate file name: requirements.docx.txt');
    await expect(validate([uploadFile('report.DOCX'), uploadFile('report.docx.TXT')]))
      .rejects.toThrow('Duplicate file name: report.docx.TXT');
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
});
