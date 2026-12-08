/**
 * CatalogCard — карточка ресурса в листинге (flows/skills/subagents).
 * Порт дословный из карточек в {Flows,Skills,Subagents}.jsx:
 *   - классы: resource-card <card-outer> status-X team-scope-corner, где
 *     <card-outer> = skill-card/subagent-card/flow-card (см. KIND_CARD_OUTER/INNER);
 *   - hoverable; onClick → navigate(`/${kind}/${item.id}`);
 *   - под Tooltip для team-scope (TEAM_SCOPE_TOOLTIP per kind);
 *   - подменю Dropdown (deprecate / remove draft) при canManageCatalog и подходящем статусе;
 *   - meta-строка из CATALOG_RESOURCE_CONFIGS[kind].metaColumns (type|risk|scope|platform|nodes);
 *   - footer с resource-chip (codingAgent) и TEAM: teamCode.
 *   - data-testid catalog-rule-card-${id} и catalog-rule-status-${id} — только для subagents.
 *
 * Сетевых вызовов НЕТ. Каталог-мутации (deprecate/remove draft) прокидываются через колбэки.
 */

import { Button, Card, Dropdown, Tooltip, Typography } from 'antd';
import type { MenuProps } from 'antd';
import { MoreOutlined } from '@ant-design/icons';
import { Link } from 'react-router-dom';
import { useTranslation } from 'react-i18next';
import { formatStatusLabel, usePageNavigation } from '@shared/index';
import { CATALOG_RESOURCE_CONFIGS } from '../model/config';
import type { CatalogItem, CatalogResourceKind } from '../model/types';

const { Text } = Typography;

// Tooltip-текст командного scope для каждого kind (source: TEAM_SCOPE_TOOLTIP).
const TEAM_SCOPE_TOOLTIP_KEY: Record<CatalogResourceKind, string> = {
  flows: 'catalog.teamScopeFlows',
  skills: 'catalog.teamScopeSkills',
  subagents: 'catalog.teamScopeSubagents',
};

// Ограничение длины имени (flows = 26, skills/subagents = 25). Порт truncateCardName.
const KIND_NAME_MAX: Record<CatalogResourceKind, number> = {
  flows: 26,
  skills: 25,
  subagents: 25,
};

// CSS-неймспейс карточки по kind (дословный порт v1). v1 эмитит сингулярные
// имена: skills/subagents → `skill-card`/`subagent-card` (одно имя для всей
// карточки); flows → `flow-card` снаружи и `minimal-card` для внутренних
// регионов. styles.css описывает именно эти селекторы; множественных вариантов
// (.subagents-card/.skills-card/.flows-card) в CSS нет, поэтому параметризация
// через множественный маршрутный kind ломала всю стилизацию карточек.
const KIND_CARD_OUTER: Record<CatalogResourceKind, string> = {
  flows: 'flow-card',
  skills: 'skill-card',
  subagents: 'subagent-card',
};
const KIND_CARD_INNER: Record<CatalogResourceKind, string> = {
  flows: 'minimal-card',
  skills: 'skill-card',
  subagents: 'subagent-card',
};

function truncateCardName(value: string, kind: CatalogResourceKind): string {
  const max = KIND_NAME_MAX[kind];
  if (!value) return '';
  if (kind === 'flows') {
    return value.length > max ? `${value.slice(0, max)}...` : value;
  }
  return value.length > max ? `${value.slice(0, Math.max(0, max - 3))}...` : value;
}

/** Контекст карточки: правила видимости меню + навигация. */
export interface CatalogCardContext {
  canManageCatalog: boolean;
  onDeprecate: (item: CatalogItem) => void;
  onRemoveDraft: (item: CatalogItem) => void;
}

export interface CatalogCardProps {
  kind: CatalogResourceKind;
  item: CatalogItem;
  context: CatalogCardContext;
}

export function CatalogCard(props: CatalogCardProps): JSX.Element {
  const { kind, item, context } = props;
  const { t } = useTranslation();
  const navigation = usePageNavigation();
  const config = CATALOG_RESOURCE_CONFIGS[kind];
  const cardOuter = KIND_CARD_OUTER[kind];
  const cardInner = KIND_CARD_INNER[kind];
  const key = item.id;

  // meta-строка строится по конфигу. literal='subagent' для subagents; 'nodes' prefixed.
  const metaSpans: JSX.Element[] = config.metaColumns.map((col) => {
    let text: string;
    if (col.literal) {
      text = t(col.literal);
    } else {
      const title = t(col.title);
      const value = (item as unknown as Record<string, unknown>)[col.key];
      const str = value == null ? '' : String(value);
      text = col.prefixed ? `${title}: ${str || '—'}` : (str || `${title}: —`);
    }
    return <span key={col.key}>{text}</span>;
  });

  const statusLabel = formatStatusLabel(item.status || 'unknown');
  const isTeam = item.scope === 'team';

  const canDeprecate = (
    context.canManageCatalog
    && item?.status === 'published'
    && (item?.lifecycleStatus == null || item?.lifecycleStatus === 'active')
  );
  const canRemoveDraft = context.canManageCatalog && item?.status === 'draft';
  const menuItems: NonNullable<MenuProps['items']> = [];
  if (canDeprecate) {
    menuItems.push({ key: 'deprecate', label: t('catalog.deprecate') });
  }
  if (canRemoveDraft) {
    menuItems.push({ key: 'remove', label: t('common.remove'), danger: true });
  }

  const cardClassName = `resource-card ${cardOuter} status-${(item.status || 'unknown').toLowerCase()}${isTeam ? ' team-scope-corner' : ''}`;
  const cardTestId = kind === 'subagents' ? `catalog-rule-card-${item.id}` : undefined;
  const statusTestId = kind === 'subagents' ? `catalog-rule-status-${item.id}` : undefined;

  const card = (
    <Card
      key={key}
      className={cardClassName}
      hoverable
      {...navigation(`/${kind}/${item.id}`)}
      {...(cardTestId ? { 'data-testid': cardTestId } : {})}
    >
      <div className={`resource-card-header ${cardInner}-header`}>
        <div className={`resource-card-title ${cardInner}-title`}>
          <Link className="resource-card-name hg-object-link" to={`/${kind}/${item.id}`} title={item.name}>{truncateCardName(item.name, kind)}</Link>
          <span className="resource-card-subtitle mono">{item.id}@{item.version}</span>
        </div>
        <div className="resource-card-actions" onClick={(event) => event.stopPropagation()}>
          <span className={`${cardInner}-status`} {...(statusTestId ? { 'data-testid': statusTestId } : {})}>
            {statusLabel}
          </span>
          {menuItems.length > 0 ? (
            <Dropdown
              trigger={['click']}
              menu={{
                items: menuItems as unknown as MenuProps['items'],
                onClick: ({ key: menuKey, domEvent }) => {
                  domEvent?.stopPropagation?.();
                  if (menuKey === 'deprecate') {
                    context.onDeprecate(item);
                  }
                  if (menuKey === 'remove') {
                    context.onRemoveDraft(item);
                  }
                },
              }}
            >
              <Button
                type="text"
                size="small"
                icon={<MoreOutlined />}
                className="resource-card-menu"
                onClick={(event) => event.stopPropagation()}
              />
            </Dropdown>
          ) : null}
        </div>
      </div>
      {item.description && <Text type="secondary" className="resource-card-description">{item.description}</Text>}
      <div className={`${cardInner}-meta-line`}>
        {metaSpans}
      </div>
      {(item.tags || []).length > 0 && (
        <div className={`resource-tags-row ${cardInner}-tags-row`}>
          {(item.tags || []).slice(0, 5).map((tag) => (
            <span key={`${key}-${tag}`} className={`resource-tag ${cardInner}-tag`}>#{tag}</span>
          ))}
        </div>
      )}
      <div className={`resource-card-footer ${cardInner}-footer`}>
        <span className={`resource-chip ${cardInner}-chip`}>{item.codingAgent || t('catalog.noAgent')}</span>
        <span className={`${cardInner}-footer-item`}>{t('catalog.teamLabel')}: {item.teamCode || t('catalog.noTeam')}</span>
      </div>
    </Card>
  );

  return isTeam ? (
    <Tooltip key={key} title={t(TEAM_SCOPE_TOOLTIP_KEY[kind])}>
      {card}
    </Tooltip>
  ) : (
    <>{card}</>
  );
}
