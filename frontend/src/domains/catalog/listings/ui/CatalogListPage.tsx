/**
 * CatalogListPage — ЕДИНАЯ страница листинга для flows/skills/subagents.
 * Параметризуется kind: CatalogResourceKind.
 *
 * Порт дословный из frontend/src/pages/{Flows,Skills,Subagents}.jsx:
 *   - <div className="cards-page"> + HeaderActionsPortal + <div className="cards-fullscreen"> + список;
 *   - loading → card-muted "Loading...";
 *   - empty → catalog-empty-state / catalog-empty-state-text с kind-текстом;
 *   - cards-grid рендерит CatalogCard для каждого item;
 *   - footer: {skills|subagents}-list-footer с кнопкой Load more;
 *   - DeprecateModal с подтверждением через catalogApi.deprecate + reload();
 *   - removeDraft через Modal.confirm + catalogApi.removeDraft + reload().
 *
 * Использует useCatalogList (URL sync, runtime-agent default, debounced load, load-more).
 */

import { useCallback, useState } from 'react';
import { Button, Modal } from 'antd';
import { useAuth, canManageCatalog as canManageCatalogRbac } from '@shared/index';
import { useCatalogList } from '../hooks/useCatalogList';
import type { CatalogItem, CatalogResourceKind } from '../model/types';
import { CatalogToolbar } from './CatalogToolbar';
import { CatalogCard } from './CatalogCard';
import { DeprecateModal } from './DeprecateModal';

const KIND_EMPTY_TEXT: Record<CatalogResourceKind, string> = {
  flows: 'No flows found. Press "New Flow" to create a new flow.',
  skills: 'No skills found. Press "New Skill" to create a new skill.',
  subagents: 'No subagents found. Press "New Subagent" to create a new subagent.',
};

const KIND_REMOVE_TITLE: Record<CatalogResourceKind, string> = {
  flows: 'Remove draft flow?',
  skills: 'Remove draft skill?',
  subagents: 'Remove draft subagent?',
};

const KIND_REMOVE_CONTENT: (ref: { id: string; version: string | null }) => string = (ref) => (
  // source: `Flow ${flow.flowId}@${flow.version} will be removed.`
  `${ref.id}@${ref.version ?? ''} will be removed.`
);

export interface CatalogListPageProps {
  kind: CatalogResourceKind;
}

export function CatalogListPage(props: CatalogListPageProps): JSX.Element {
  const { kind } = props;
  const { user } = useAuth();
  const canManage = canManageCatalogRbac(user);

  const list = useCatalogList(kind);
  const {
    items,
    loading,
    loadingMore,
    hasMore,
    filters,
    setFilters,
    codingAgents,
    loadMore,
    deprecate: deprecateMutation,
    removeDraft: removeDraftMutation,
  } = list;

  const [deprecateTarget, setDeprecateTarget] = useState<CatalogItem | null>(null);
  const [deprecating, setDeprecating] = useState(false);

  const onDeprecate = useCallback((item: CatalogItem) => {
    setDeprecateTarget(item);
  }, []);

  const openRemoveDraftConfirm = useCallback(
    (item: CatalogItem) => {
      Modal.confirm({
        title: KIND_REMOVE_TITLE[kind],
        content: `${kind === 'flows' ? 'Flow' : kind === 'skills' ? 'Skill' : 'Subagent'} ${KIND_REMOVE_CONTENT({ id: item.id, version: item.version })}`,
        okText: 'Remove',
        okButtonProps: { danger: true },
        cancelText: 'Cancel',
        onOk: async () => {
          // Сообщение об ошибке показывает сам hook (removeDraft); здесь — только триггер.
          await removeDraftMutation({ id: item.id, version: item.version });
        },
      });
    },
    [kind, removeDraftMutation],
  );

  const cardContext = { canManageCatalog: canManage, onDeprecate, onRemoveDraft: openRemoveDraftConfirm };

  const requestDeprecation = async (): Promise<void> => {
    if (!deprecateTarget) return;
    setDeprecating(true);
    try {
      const ok = await deprecateMutation(deprecateTarget.id);
      if (ok) setDeprecateTarget(null);
    } finally {
      setDeprecating(false);
    }
  };

  // footer-класс: skills-list-footer для flows/skills (как в source); subagents-list-footer для subagents.
  const footerClass = kind === 'subagents' ? 'subagents-list-footer' : 'skills-list-footer';
  const footerCenterClass = kind === 'subagents' ? 'subagents-list-footer-center' : 'skills-list-footer-center';

  return (
    <div className="cards-page">
      <CatalogToolbar
        kind={kind}
        filters={filters}
        onFiltersChange={setFilters}
        codingAgents={codingAgents}
        canManageCatalog={canManage}
      />

      <div className="cards-fullscreen">
        {loading ? (
          <div className="card-muted">Loading...</div>
        ) : items.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              {KIND_EMPTY_TEXT[kind]}
            </div>
          </div>
        ) : (
          <div className="cards-grid">
            {items.map((item) => (
              <CatalogCard key={item.id} kind={kind} item={item} context={cardContext} />
            ))}
          </div>
        )}
        {!loading && items.length > 0 && (
          <div className={footerClass}>
            <div className={footerCenterClass}>
              {hasMore && (
                <Button
                  type="default"
                  onClick={loadMore}
                  loading={loadingMore}
                  disabled={loadingMore}
                >
                  Load more
                </Button>
              )}
            </div>
          </div>
        )}
      </div>

      <DeprecateModal
        kind={kind}
        open={!!deprecateTarget}
        target={deprecateTarget}
        confirming={deprecating}
        onCancel={() => setDeprecateTarget(null)}
        onConfirm={() => {
          void requestDeprecation();
        }}
      />
    </div>
  );
}

/** FlowsPage — тонкая обёртка вокруг CatalogListPage с kind="flows". */
export function FlowsPage(): JSX.Element {
  return <CatalogListPage kind="flows" />;
}

/** SkillsPage — тонкая обёртка с kind="skills". */
export function SkillsPage(): JSX.Element {
  return <CatalogListPage kind="skills" />;
}

/** SubagentsPage — тонкая обёртка с kind="subagents". */
export function SubagentsPage(): JSX.Element {
  return <CatalogListPage kind="subagents" />;
}
