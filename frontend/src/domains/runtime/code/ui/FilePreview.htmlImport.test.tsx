import { fireEvent, render, screen } from '@testing-library/react';
import { expect, it, vi } from 'vitest';
import { i18n } from '@shared/index';
import FileEditorPane from './FileEditorPane';
import type { DataSourceAdapter } from '../model/types';

vi.mock('./DesignReviewWorkbench', () => {
  throw new Error('Failed to load HTML preview module');
});

vi.mock('./DiffViewer', () => ({
  default: ({ content }: { content?: string }) => <div data-testid="source-content">{content}</div>,
}));

it('keeps the file pane available when the HTML preview module fails to load', async () => {
  await i18n.changeLanguage('en');
  const content = '<h1>Review screen</h1>';
  render(<FileEditorPane selectedPath="screens/index.html" viewMode="file" viewData={{ content, language: 'html' }}
    diffMode="side-by-side" onDiffModeChange={vi.fn()} dataSource={{} as DataSourceAdapter} hasChanges={false} />);

  expect(await screen.findByText('Unable to load the design preview')).toBeInTheDocument();
  fireEvent.click(screen.getByText('Source'));
  expect(screen.getByTestId('source-content')).toHaveTextContent(content);
});
