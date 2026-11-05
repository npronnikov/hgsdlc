/**
 * SkillBasicFields — тонкая обёртка над CatalogBasicFields для skill.
 *
 * Сохраняет исходный контракт SkillBasicFieldsProps (consumers не править). Реальный рендер —
 * в generic-компоненте.
 */

import { CatalogBasicFields } from './CatalogBasicFields';
import type { TagSelectOption } from '../model/types';

export { SKILL_DESCRIPTION_MAX_LENGTH } from './CatalogBasicFields';

export interface SkillBasicFieldsProps {
  isEditing: boolean;
  isCreateRoute: boolean;
  selectedSkillId: string | null;
  name: string;
  description: string;
  skillId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  platformCode: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  skillKind: string;
  onNameChange: (v: string) => void;
  onDescriptionChange: (v: string) => void;
  onSkillIdChange: (v: string) => void;
  onCodingAgentChange: (v: string) => void;
  onTeamCodeChange: (v: string) => void;
  onScopeChange: (v: string) => void;
  onPlatformCodeChange: (v: string) => void;
  onTagsChange: (v: string[]) => void;
  onSkillKindChange: (v: string) => void;
  versionSelectNode: JSX.Element;
  statusNode: JSX.Element | null;
  fieldErrors?: Record<string, string[]>;
}

export function SkillBasicFields(props: SkillBasicFieldsProps): JSX.Element {
  const {
    selectedSkillId, skillId, onSkillIdChange,
    ...rest
  } = props;
  return (
    <CatalogBasicFields
      kind="skill"
      isNew={!selectedSkillId}
      selectedResourceId={selectedSkillId}
      resourceId={skillId}
      onResourceIdChange={onSkillIdChange}
      {...rest}
    />
  );
}
