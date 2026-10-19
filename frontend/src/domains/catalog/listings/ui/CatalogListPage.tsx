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

import { useCallback, useRef, useState } from 'react';
import { Button } from 'antd';
import { useTranslation } from 'react-i18next';
import { useAuth, canManageCatalog as canManageCatalogRbac } from '@shared/index';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { usePermissionModal } from '@shared/rbac/PermissionModal';
import { useCatalogList } from '../hooks/useCatalogList';
import type { CatalogItem, CatalogResourceKind } from '../model/types';
import { CatalogToolbar } from './CatalogToolbar';
import { CatalogCard } from './CatalogCard';
import { DeprecateModal } from './DeprecateModal';

const EMPTY_TEXT_KEY: Record<CatalogResourceKind, string> = {
  flows: 'catalog.emptyFlows',
  skills: 'catalog.emptySkills',
  subagents: 'catalog.emptySubagents',
};

const REMOVE_TITLE_KEY: Record<CatalogResourceKind, string> = {
  flows: 'catalog.removeDraftTitleFlows',
  skills: 'catalog.removeDraftTitleSkills',
  subagents: 'catalog.removeDraftTitleSubagents',
};

const REMOVE_CONTENT_KEY: Record<CatalogResourceKind, string> = {
  flows: 'catalog.removeDraftContentFlows',
  skills: 'catalog.removeDraftContentSkills',
  subagents: 'catalog.removeDraftContentSubagents',
};

export interface CatalogListPageProps {
  kind: CatalogResourceKind;
}

export function CatalogListPage(props: CatalogListPageProps): JSX.Element {
  const { kind } = props;
  const { t } = useTranslation();
  const { user } = useAuth();
  const canManage = canManageCatalogRbac(user);
  const visible = usePermissionVisibility();
  const canMutate = useRef(false);
  canMutate.current = visible && canManage;
  const modal = usePermissionModal(canManage);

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
    if (canMutate.current) setDeprecateTarget(item);
  }, []);

  const openRemoveDraftConfirm = useCallback(
    (item: CatalogItem) => {
      if (!canMutate.current) return;
      modal.confirm({
        title: t(REMOVE_TITLE_KEY[kind]),
        content: t(REMOVE_CONTENT_KEY[kind], { id: item.id, version: item.version ?? '' }),
        okText: t('common.remove'),
        okButtonProps: { danger: true },
        cancelText: t('common.cancel'),
        onOk: async () => {
          if (!canMutate.current) return Promise.reject();
          // Сообщение об ошибке показывает сам hook (removeDraft); здесь — только триггер.
          await removeDraftMutation({ id: item.id, version: item.version });
        },
      });
    },
    [kind, modal, removeDraftMutation, t],
  );

  const cardContext = { canManageCatalog: canManage, onDeprecate, onRemoveDraft: openRemoveDraftConfirm };

  const requestDeprecation = async (): Promise<void> => {
    if (!canMutate.current || !deprecateTarget) return;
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
          <div className="card-muted">{t('common.loading')}</div>
        ) : items.length === 0 ? (
          <div className="catalog-empty-state">
            <div className="card-muted catalog-empty-state-text">
              {t(EMPTY_TEXT_KEY[kind])}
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
                  {t('common.loadMore')}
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
