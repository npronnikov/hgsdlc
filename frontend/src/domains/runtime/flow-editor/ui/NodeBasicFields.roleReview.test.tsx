import { fireEvent, render, screen } from '@testing-library/react';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { NodeBasicFields } from './NodeBasicFields';
import type { UseFlowEditorResult } from '../hooks/useFlowEditor';
const auth = vi.hoisted(() => ({ roleCatalog: null as unknown, roleCatalogLoading: false, roleCatalogError: null as string | null, reloadRoleCatalog: vi.fn() }));
vi.mock('@shared/index', async () => ({ ...await vi.importActual('@shared/index'), useAuth: () => auth }));
const catalog = (exclude = true) => ({
  roles: ['Assignee', 'NewServerRole', 'InputA', 'InputB'].map(id => ({ id, scope: 'team', label: `Label ${id}`, category: 'member' })),
  assignments: { approval_assignees: ['Assignee', 'NewServerRole'], approval_reviewers: ['Assignee', 'NewServerRole'], human_input_roles: ['InputA', 'InputB'] },
  defaults: { approval_assignee: 'Assignee', human_input_roles: ['InputB'] }, constraints: { reviewers_exclude_assignee: exclude },
});
const editor = (fields: Record<string, unknown> = {}, kind = 'human_approval'): UseFlowEditorResult => ({
  selectedNode: { id: 'review', position: { x: 0, y: 0 }, data: { title: 'Review', nodeKind: kind, ...fields } },
  selectedNodeKind: kind, nodeIdDraft: 'review', isReadOnly: false, updateSelectedNode: vi.fn(),
} as unknown as UseFlowEditorResult);
const selectFor = (label: string): HTMLElement => screen.getByText(label).parentElement!.querySelector('.ant-select')!;

describe('server assignment controls', () => {
  beforeEach(() => { auth.roleCatalog = catalog(); auth.roleCatalogError = null; auth.roleCatalogLoading = false; auth.reloadRoleCatalog.mockClear(); });
  it('displays the server default without persisting it and offers new server roles', () => {
    const instance = editor();
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByTitle('Label Assignee')).toBeInTheDocument();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
    fireEvent.mouseDown(selectFor('Reviewer roles (optional)').querySelector('.ant-select-selector')!);
    expect(screen.getByTitle('Label NewServerRole')).toBeInTheDocument();
    expect(screen.queryAllByTitle('Label Assignee')).toHaveLength(1);
  });
  it.each([true, false])('filters reviewers only when the server constraint is %s', exclude => {
    auth.roleCatalog = catalog(exclude);
    const instance = editor({ assignee: 'Assignee', reviewers: ['NewServerRole'] });
    render(<NodeBasicFields editor={instance} />);
    fireEvent.mouseDown(selectFor('Assignee role').querySelector('.ant-select-selector')!);
    fireEvent.click(screen.getAllByTitle('Label NewServerRole').at(-1)!);
    expect(instance.updateSelectedNode).toHaveBeenCalledWith({ assignee: 'NewServerRole', ...(exclude ? { reviewers: undefined } : {}) });
  });
  it('uses revision-owned normalization for display and filtering without changing the raw draft', () => {
    const instance = editor({ assignee: 'raw-assignee', reviewers: ['raw-reviewer'] });
    instance.normalizedAssignments = { review: { assignee: 'Assignee', reviewers: ['NewServerRole'] } };
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByTitle('Label Assignee')).toBeInTheDocument();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
    fireEvent.mouseDown(selectFor('Assignee role').querySelector('.ant-select-selector')!);
    fireEvent.click(screen.getAllByTitle('Label NewServerRole').at(-1)!);
    expect(instance.updateSelectedNode).toHaveBeenCalledWith({ assignee: 'NewServerRole', reviewers: undefined });
    expect(instance.selectedNode?.data.assignee).toBe('raw-assignee');
  });
  it('shows all server input options and retains multiple current assignments', () => {
    render(<NodeBasicFields editor={editor({ allowedRoles: ['InputA', 'Historic'] }, 'human_input')} />);
    expect(screen.getByTitle('Historic')).toBeInTheDocument();
    fireEvent.mouseDown(selectFor('Approve/Input role').querySelector('.ant-select-selector')!);
    expect(screen.getByTitle('Label InputB')).toBeInTheDocument();
  });
  it('preserves invalid assignments during metadata failure and exposes retry', () => {
    auth.roleCatalog = null; auth.roleCatalogError = 'Catalog unavailable';
    const instance = editor({ assignee: 'Historic', reviewers: 'invalid scalar' });
    render(<NodeBasicFields editor={instance} />);
    expect(screen.getByTitle('Historic')).toBeInTheDocument();
    expect(screen.getByText('"invalid scalar"')).toBeInTheDocument();
    expect(selectFor('Assignee role')).toHaveClass('ant-select-disabled');
    fireEvent.click(screen.getByRole('button', { name: 'Retry' }));
    expect(auth.reloadRoleCatalog).toHaveBeenCalledOnce();
    expect(instance.updateSelectedNode).not.toHaveBeenCalled();
  });
});
