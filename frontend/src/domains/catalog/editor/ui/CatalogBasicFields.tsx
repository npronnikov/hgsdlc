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
  { value: 'FRONT', label: 'Frontend' },
  { value: 'BACK', label: 'Backend' },
  { value: 'DATA', label: 'Data' },
];

const SKILL_KIND_OPTIONS = [
  { value: 'analysis', label: 'Analysis' },
  { value: 'code', label: 'Code' },
  { value: 'review', label: 'Review' },
  { value: 'refactor', label: 'Refactor' },
  { value: 'qa', label: 'Qa' },
  { value: 'ops', label: 'Ops' },
  { value: 'plan', label: 'Plan' },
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
  } = props;
  const isSkill = kind === 'skill';
  const titleText = isSkill ? 'Skill fields' : 'Subagent fields';
  const idLabel = isSkill ? 'ID Skill' : 'ID Subagent';
  const idPlaceholder = isSkill ? 'update-requirements' : 'reviewer';
  const idTitle = isSkill
    ? 'Stable skill identifier used in canonical_name and references.'
    : 'Stable subagent identifier used in canonical_name and references.';
  const codingAgentTitle = isSkill
    ? 'Which coding agent this skill is executed with.'
    : 'Which coding agent this subagent is executed with.';
  const nameTitle = isSkill
    ? 'Short display name of the skill in the catalog.'
    : 'Short display name of the subagent in the catalog.';
  const namePlaceholder = isSkill ? 'Update requirements' : 'Reviewer';
  const descriptionPlaceholder = isSkill
    ? 'Brief description of the Skill purpose'
    : 'Brief description of the Subagent purpose';
  const descriptionTitle = isSkill
    ? 'Short skill purpose description for search and cards.'
    : 'Short subagent purpose description for search and cards.';
  const teamCodeTitle = isSkill
    ? 'Owner team code for this skill.'
    : 'Owner team code for this subagent.';

  return (
    <Card className="skill-fields-panel">
      <div className="rule-fields-header">
        <Title level={5} style={{ margin: 0 }}>{titleText}</Title>
        {!isNew ? versionSelectNode : <span className="rule-version-pill">new</span>}
      </div>
      <div style={{ marginTop: 8 }}>
        <Text className="muted">{requiredLabel('Coding agent')}</Text>
        <Select
          value={codingAgent || undefined}
          onChange={onCodingAgentChange}
          options={CODING_AGENT_OPTIONS}
          placeholder="Select coding agent"
          title={codingAgentTitle}
          style={{ width: '100%', marginTop: 4 }}
          disabled={!isEditing}
        />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel('Name')}</Text>
        <Input
          value={name}
          onChange={(event) => onNameChange(event.target.value)}
          placeholder={namePlaceholder}
          title={nameTitle}
          style={{ marginTop: 4 }}
          disabled={!isEditing}
        />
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
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel('Description')}</Text>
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
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel('Team code')}</Text>
        <Input
          value={teamCode}
          onChange={(event) => onTeamCodeChange(event.target.value)}
          placeholder="platform-team"
          title={teamCodeTitle}
          style={{ marginTop: 4 }}
          disabled={!isEditing}
        />
      </div>
      <div style={{ marginTop: 12 }}>
        <Text className="muted">{requiredLabel('Scope')}</Text>
        <Select
          value={scope || undefined}
          onChange={onScopeChange}
          options={SCOPE_OPTIONS}
          placeholder="Select scope"
          style={{ width: '100%', marginTop: 4 }}
          disabled={!isEditing}
        />
      </div>
      {isSkill && onPlatformCodeChange && (
        <div style={{ marginTop: 12 }}>
          <Text className="muted">{requiredLabel('Platform')}</Text>
          <Select
            value={platformCode || undefined}
            onChange={onPlatformCodeChange}
            options={PLATFORM_OPTIONS}
            placeholder="Select platform"
            title="Skill target platform: FRONT, BACK, or DATA."
            style={{ width: '100%', marginTop: 4 }}
            disabled={!isEditing}
          />
        </div>
      )}
      <div style={{ marginTop: 12 }}>
        <Text className="muted">Tags</Text>
        <Select
          mode="tags"
          value={tags}
          onChange={onTagsChange}
          options={tagOptions}
          placeholder="Add tags"
          title="Tags used for filtering and search."
          style={{ width: '100%', marginTop: 4 }}
          disabled={!isEditing}
        />
      </div>
      {isSkill && onSkillKindChange && (
        <div style={{ marginTop: 12 }}>
          <Text className="muted">{requiredLabel('Skill kind')}</Text>
          <Select
            value={skillKind || undefined}
            onChange={onSkillKindChange}
            options={SKILL_KIND_OPTIONS}
            placeholder="Select skill kind"
            title="Skill type (analysis/code/review/refactor/qa/ops)."
            style={{ width: '100%', marginTop: 4 }}
            disabled={!isEditing}
          />
        </div>
      )}
      {!isCreateRoute && statusNode && (
        <div style={{ marginTop: 12 }}>
          <Text className="muted">Publication status</Text>
          <div style={{ marginTop: 4 }}>{statusNode}</div>
        </div>
      )}
    </Card>
  );
}
