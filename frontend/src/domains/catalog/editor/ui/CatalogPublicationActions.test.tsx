import { fireEvent, render, screen } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { CatalogPublicationActions, type CatalogPublicationActionsProps } from './CatalogPublicationActions';

function makeProps(overrides: Partial<CatalogPublicationActionsProps> = {}): CatalogPublicationActionsProps {
  return {
    kind: 'skill',
    canManageCatalog: true,
    isEditing: false,
    currentStatus: 'draft',
    canEditCurrentDraft: true,
    scope: 'team',
    nextDraftVersion: '1.1',
    onCreateNewVersion: vi.fn(),
    onBeginEdit: vi.fn(),
    onPublishTeam: vi.fn(),
    onOpenPublishDialog: vi.fn(),
    onSave: vi.fn(),
    publishDialogOpen: false,
    publishVariant: 'minor',
    onClosePublishDialog: vi.fn(),
    onConfirmPublish: vi.fn(),
    onPublishVariantChange: vi.fn(),
    ...overrides,
  };
}

describe('CatalogPublicationActions', () => {
  it('routes skill draft actions through the Actions menu', async () => {
    const onDeleteDraft = vi.fn();
    const props = makeProps({ canDeleteDraft: true, onDeleteDraft });
    render(<CatalogPublicationActions {...props} />);

    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    expect(await screen.findByRole('menuitem', { name: /Edit/ })).toBeInTheDocument();
    fireEvent.click(screen.getByRole('menuitem', { name: /Publish/ }));
    expect(props.onPublishTeam).toHaveBeenCalledOnce();
    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    fireEvent.click(screen.getByRole('menuitem', { name: /Delete draft/ }));
    expect(onDeleteDraft).toHaveBeenCalledOnce();
  });

  it('opens the publication request for an organization draft', async () => {
    const onOpenPublishDialog = vi.fn();
    const props = makeProps({ kind: 'subagent', scope: 'organization', onOpenPublishDialog });
    render(<CatalogPublicationActions {...props} />);

    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    fireEvent.click(await screen.findByRole('menuitem', { name: /Request publication/ }));
    expect(onOpenPublishDialog).toHaveBeenCalledOnce();
  });

  it('keeps disabled draft actions disabled while allowing withdrawal', async () => {
    const onWithdrawPublication = vi.fn();
    const props = makeProps({
      kind: 'subagent', scope: 'organization', canEditCurrentDraft: false,
      canWithdrawPublication: true, onWithdrawPublication,
    });
    render(<CatalogPublicationActions {...props} />);

    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    expect(await screen.findByRole('menuitem', { name: /Edit/ })).toHaveAttribute('aria-disabled', 'true');
    expect(screen.getByRole('menuitem', { name: /Request publication/ })).toHaveAttribute('aria-disabled', 'true');
    fireEvent.click(screen.getByRole('menuitem', { name: /Withdraw request/ }));
    expect(onWithdrawPublication).toHaveBeenCalledOnce();
  });

  it('offers new version and PR access for a published subagent', async () => {
    const onCreateNewVersion = vi.fn();
    const props = makeProps({
      kind: 'subagent', currentStatus: 'published', publishedPrUrl: 'https://example.com/pr/1',
      onCreateNewVersion,
    });
    render(<CatalogPublicationActions {...props} />);

    fireEvent.click(screen.getByRole('button', { name: /Actions/ }));
    expect(await screen.findByRole('link', { name: 'Open PR' })).toHaveAttribute('href', 'https://example.com/pr/1');
    fireEvent.click(screen.getByRole('menuitem', { name: /Create new version 1\.1/ }));
    expect(onCreateNewVersion).toHaveBeenCalledOnce();
  });

  it.each(['skill', 'subagent'] as const)(
    'shows the only published %s action as a primary button', (kind) => {
      const onCreateNewVersion = vi.fn();
      const props = makeProps({ kind, currentStatus: 'published', onCreateNewVersion });
      render(<CatalogPublicationActions {...props} />);

      expect(screen.queryByRole('button', { name: /Actions/ })).not.toBeInTheDocument();
      const action = screen.getByRole('button', { name: /Create new version 1\.1/ });
      expect(action).toHaveClass('ant-btn-primary');
      fireEvent.click(action);
      expect(onCreateNewVersion).toHaveBeenCalledOnce();
    },
  );

  it('opens the only PR action as a primary link', () => {
    const props = makeProps({
      kind: 'subagent', canManageCatalog: false,
      currentStatus: 'published', publishedPrUrl: 'https://example.com/pr/1',
    });
    render(<CatalogPublicationActions {...props} />);

    expect(screen.queryByRole('button', { name: /Actions/ })).not.toBeInTheDocument();
    const action = screen.getByRole('link', { name: /Open PR/ });
    expect(action).toHaveAttribute('href', 'https://example.com/pr/1');
    expect(action).toHaveClass('ant-btn-primary');
  });

  it('shows save and cancel in edit mode', () => {
    const onSave = vi.fn();
    const onCancel = vi.fn();
    const props = makeProps({
      kind: 'subagent', isEditing: true, publishedPrUrl: 'https://example.com/pr/1',
      onSave, onCancel,
    });
    render(<CatalogPublicationActions {...props} />);

    expect(screen.queryByRole('button', { name: /Actions/ })).not.toBeInTheDocument();
    expect(screen.getByRole('link', { name: 'Open PR' })).toHaveAttribute('href', 'https://example.com/pr/1');
    fireEvent.click(screen.getByRole('button', { name: 'Cancel' }));
    fireEvent.click(screen.getByRole('button', { name: 'Save' }));
    expect(onCancel).toHaveBeenCalledOnce();
    expect(onSave).toHaveBeenCalledOnce();
  });
});
