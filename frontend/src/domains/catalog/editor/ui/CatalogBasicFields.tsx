/**
 * CatalogBasicFields — generic блок базовых полей ресурса каталога.
 *
 * Объединение SkillBasicFields и SubagentBasicFields:
 *   - общие поля: codingAgent, name, id, description, teamCode, scope, tags;
 *   - skill-only: platformCode, skillKind (внизу списка);
 *   - subagent-only: publishedPrUrl-специфичные поля НЕ здесь (только в публикации);
 *
 * Контракт сохранён: className/placeholder/title 1:1 (R9).
 *
 * UI-only.
 */

import { Card, Input, Select, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { TagSelectOption } from '../model/types';
import type { CatalogResourceKind } from '../hooks/useCatalogEditor';

const { Title, Text } = Typography;

const CODING_AGENT_OPTIONS = [
  { value: 'qwen', label: 'qwen' },
  { value: 'gigacode', label: 'gigacode' },
  { value: 'claude', label: 'claude' },
  { value: 'codex', label: 'codex' },
  { value: 'opencode', label: 'opencode' },
];

const PLATFORM_OPTIONS = [
  { value: 'FRONT', labelKey: 'catalog.platformFrontend' },
  { value: 'BACK', labelKey: 'catalog.platformBackend' },
  { value: 'DATA', labelKey: 'catalog.platformData' },
];

const SKILL_KIND_OPTIONS = [
  { value: 'analysis', labelKey: 'catalog.skillKindAnalysis' },
  { value: 'code', labelKey: 'catalog.skillKindCode' },
  { value: 'review', labelKey: 'catalog.skillKindReview' },
  { value: 'refactor', labelKey: 'catalog.skillKindRefactor' },
  { value: 'qa', labelKey: 'catalog.skillKindQa' },
  { value: 'ops', labelKey: 'catalog.skillKindOps' },
  { value: 'plan', labelKey: 'catalog.skillKindPlan' },
];

const SCOPE_OPTIONS = [
  { value: 'organization', label: 'Organization' },
  { value: 'team', label: 'Team' },
];

export const SKILL_DESCRIPTION_MAX_LENGTH = 1024;

function requiredLabel(label: string): string {
  return `${label} *`;
}

export interface CatalogBasicFieldsProps {
  kind: CatalogResourceKind;
  // control
  isEditing: boolean;
  isCreateRoute: boolean;
  isNew: boolean;
  selectedResourceId: string | null;
  // values
  name: string;
  description: string;
  resourceId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  // skill-only
  platformCode?: string;
  skillKind?: string;
  // setters
  onNameChange: (v: string) => void;
  onDescriptionChange: (v: string) => void;
  onResourceIdChange: (v: string) => void;
  onCodingAgentChange: (v: string) => void;
  onTeamCodeChange: (v: string) => void;
  onScopeChange: (v: string) => void;
  onTagsChange: (v: string[]) => void;
  onPlatformCodeChange?: (v: string) => void;
  onSkillKindChange?: (v: string) => void;
  // subnodes
  versionSelectNode: JSX.Element;
  statusNode: JSX.Element | null;
  /**
   * Серверные диагностики по wire-именам полей (useCatalogEditor.saveFeedback.fieldErrors):
   * показываются под соответствующим инпутом, сводка остаётся полной.
   */
  fieldErrors?: Record<string, string[]>;
}

function FieldErrorLine({ texts }: { texts?: string[] }): JSX.Element | null {
  if (!texts || texts.length === 0) {
    return null;
  }
  return (
    <div role="alert" style={{ color: '#cf1322', fontSize: 12, marginTop: 4, overflowWrap: 'anywhere', whiteSpace: 'pre-wrap' }}>
      {texts.map((text, index) => (
        <div key={`${index}:${text.slice(0, 24)}`}>{text}</div>
      ))}
    </div>
  );
}

export function CatalogBasicFields(props: CatalogBasicFieldsProps): JSX.Element {
  const {
    kind,
    isEditing,
    isCreateRoute,
    isNew,
    selectedResourceId,
    name,
    description,
    resourceId,
    codingAgent,
    teamCode,
    scope,
    tags,
    tagOptions,
    platformCode,
    skillKind,
    onNameChange,
    onDescriptionChange,
    onResourceIdChange,
    onCodingAgentChange,
    onTeamCodeChange,
    onScopeChange,
    onTagsChange,
    onPlatformCodeChange,
    onSkillKindChange,
    versionSelectNode,
    statusNode,
    fieldErrors,
  } = props;
  const { t } = useTranslation();
  const isSkill = kind === 'skill';
  const idWireKey = isSkill ? 'skill_id' : 'subagent_id';
  const titleText = isSkill ? t('catalog.skillFields') : t('catalog.subagentFields');
  const idLabel = isSkill ? t('catalog.idSkill') : t('catalog.idSubagent');
  const idPlaceholder = isSkill ? 'update-requirements' : 'reviewer';
  const idTitle = isSkill
    ? t('catalog.idTitleSkill')
    : t('catalog.idTitleSubagent');
  const codingAgentTitle = isSkill
    ? t('catalog.codingAgentTitleSkill')
    : t('catalog.codingAgentTitleSubagent');
  const nameTitle = isSkill
    ? t('catalog.nameTitleSkill')
    : t('catalog.nameTitleSubagent');
  const namePlaceholder = isSkill ? 'Update requirements' : 'Reviewer';
  const descriptionPlaceholder = isSkill
    ? t('catalog.descPlaceholderSkill')
    : t('catalog.descPlaceholderSubagent');
  const descriptionTitle = isSkill
    ? t('catalog.descTitleSkill')
    : t('catalog.descTitleSubagent');
  const teamCodeTitle = isSkill
    ? t('catalog.teamCodeTitleSkill')
    : t('catalog.teamCodeTitleSubagent');
  const scopeOptions = SCOPE_OPTIONS.map((option) => ({
    value: option.value,
    label: option.value === 'team' ? t('catalog.scopeTeam') : t('catalog.scopeOrganization'),
  }));
  const platformOptions = PLATFORM_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));
  const skillKindOptions = SKILL_KIND_OPTIONS.map((option) => ({ value: option.value, label: t(option.labelKey) }));

  return (
    <Card className="skill-fields-panel">
      <div className="rule-fields-header">
        <Title level={5} style={{ margin: 0 }}>{titleText}</Title>
        {!isNew ? versionSelectNode : <span className="rule-version-pill">{t('catalog.newPill')}</span>}
      </div>
      <div style={{ marginTop: 8 }}>
        <Text className="muted">{requiredLabel(t('catalog.codingAgent'))}</Text>
        <Select
          value={codingAgent || undefined}
          onChange={onCodingAgentChange}
          options={CODING_AGENT_OPTIONS}
          placeholder={t('catalog.selectCodingAgent')}
          title={codingAgentTitle}
          style={{ width: '100%', marginTop: 4 }}
          disabled={!isEditing}
        />
        <FieldErrorLine texts={fieldErrors?.coding_agent} />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel(t('catalog.name'))}</Text>
        <Input
          value={name}
          onChange={(event) => onNameChange(event.target.value)}
          placeholder={namePlaceholder}
          title={nameTitle}
          style={{ marginTop: 4 }}
          disabled={!isEditing}
        />
        <FieldErrorLine texts={fieldErrors?.name} />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel(idLabel)}</Text>
        <Input
          value={resourceId}
          onChange={(event) => onResourceIdChange(event.target.value)}
          placeholder={idPlaceholder}
          title={idTitle}
          style={{ marginTop: 4 }}
          disabled={!isEditing || !!selectedResourceId}
        />
        <FieldErrorLine texts={fieldErrors?.[idWireKey]} />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel(t('catalog.description'))}</Text>
        <Input.TextArea
          value={description}
          onChange={(event) => onDescriptionChange(event.target.value)}
          rows={4}
          maxLength={isSkill ? SKILL_DESCRIPTION_MAX_LENGTH : undefined}
          placeholder={descriptionPlaceholder}
          title={descriptionTitle}
          style={{ marginTop: 4 }}
          disabled={!isEditing}
        />
        <FieldErrorLine texts={fieldErrors?.description} />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel(t('catalog.teamCode'))}</Text>
        <Input
          value={teamCode}
          onChange={(event) => onTeamCodeChange(event.target.value)}
          placeholder="platform-team"
          title={teamCodeTitle}
          style={{ marginTop: 4 }}
          disabled={!isEditing}
        />
        <FieldErrorLine texts={fieldErrors?.team_code} />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel(t('catalog.scope'))}</Text>
        <Select
          value={scope || undefined}
          onChange={onScopeChange}
          options={scopeOptions}
          placeholder={t('catalog.selectScope')}
          style={{ width: '100%', marginTop: 4 }}
          disabled={!isEditing}
        />
      </div>
      {isSkill && onPlatformCodeChange && (
        <div style={{ marginTop: 12 }}>
          <Text className="muted">{requiredLabel(t('catalog.platform'))}</Text>
          <Select
            value={platformCode || undefined}
            onChange={onPlatformCodeChange}
            options={platformOptions}
            placeholder={t('catalog.selectPlatform')}
            title={t('catalog.platformTitle')}
            style={{ width: '100%', marginTop: 4 }}
            disabled={!isEditing}
          />
        </div>
      )}
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{t('catalog.tags')}</Text>
        <Select
          mode="tags"
          value={tags}
          onChange={onTagsChange}
          options={tagOptions}
          placeholder={t('catalog.addTags')}
          title={t('catalog.tagsTitle')}
          style={{ width: '100%', marginTop: 4 }}
          disabled={!isEditing}
        />
      </div>
      {isSkill && onSkillKindChange && (
        <div style={{ marginTop: 12 }}>
          <Text className="muted">{requiredLabel(t('catalog.skillKind'))}</Text>
          <Select
            value={skillKind || undefined}
            onChange={onSkillKindChange}
            options={skillKindOptions}
            placeholder={t('catalog.selectSkillKind')}
            title={t('catalog.skillKindTitle')}
            style={{ width: '100%', marginTop: 4 }}
            disabled={!isEditing}
          />
        </div>
      )}
      {!isCreateRoute && statusNode && (
        <div style={{ marginTop: 12 }}>
          <Text className="muted">{t('catalog.publicationStatus')}</Text>
          <div style={{ marginTop: 4 }}>{statusNode}</div>
        </div>
      )}
    </Card>
  );
}
