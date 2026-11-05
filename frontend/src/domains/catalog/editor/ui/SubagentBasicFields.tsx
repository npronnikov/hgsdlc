/**
 * SubagentBasicFields — тонкая обёртка над CatalogBasicFields для subagent.
 *
 * Сохраняет исходный контракт SubagentBasicFieldsProps (consumers не править). Реальный рендер —
 * в generic-компоненте. subagent не имеет platform/kind полей.
 */

import { CatalogBasicFields } from './CatalogBasicFields';
import type { TagSelectOption } from '../model/types';

export interface SubagentBasicFieldsProps {
  isReadOnly: boolean;
  isCreateRoute: boolean;
  isNewSubagent: boolean;
  selectedSubagentId: string | null;
  name: string;
  description: string;
  subagentId: string;
  codingAgent: string;
  teamCode: string;
  scope: string;
  tags: string[];
  tagOptions: TagSelectOption[];
  onNameChange: (v: string) => void;
  onDescriptionChange: (v: string) => void;
  onSubagentIdChange: (v: string) => void;
  onCodingAgentChange: (v: string) => void;
  onTeamCodeChange: (v: string) => void;
  onScopeChange: (v: string) => void;
  onTagsChange: (v: string[]) => void;
  versionSelectNode: JSX.Element;
  statusNode: JSX.Element | null;
  fieldErrors?: Record<string, string[]>;
}

export function SubagentBasicFields(props: SubagentBasicFieldsProps): JSX.Element {
  const {
    isReadOnly,
    isCreateRoute,
    isNewSubagent,
    selectedSubagentId,
    subagentId,
    onSubagentIdChange,
    ...rest
  } = props;
  return (
    <CatalogBasicFields
      kind="subagent"
      isEditing={!isReadOnly}
      isCreateRoute={isCreateRoute}
      isNew={isNewSubagent}
      selectedResourceId={selectedSubagentId}
      resourceId={subagentId}
      onResourceIdChange={onSubagentIdChange}
      {...rest}
    />
  );
}
