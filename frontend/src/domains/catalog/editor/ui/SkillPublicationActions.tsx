/**
 * SkillPublicationActions — тонкая обёртка над CatalogPublicationActions для skill.
 *
 * Сохраняет исходный контракт SkillPublicationActionsProps (consumers не править).
 */

import { CatalogPublicationActions } from './CatalogPublicationActions';
import type { PublishVariant } from '../model/types';

export interface SkillPublicationActionsProps {
  canManageCatalog: boolean;
  isEditing: boolean;
  currentStatus: string;
  canEditCurrentDraft: boolean;
  canDeleteDraft: boolean;
  canWithdrawPublication: boolean;
  onWithdrawPublication: () => void;
  scope: string;
  nextDraftVersion: string;
  onCreateNewVersion: () => void;
  onBeginEdit: () => void;
  onPublishTeam: () => void;
  onOpenPublishDialog: () => void;
  onDeleteDraft: () => void;
  onSave: () => void;
  publishDialogOpen: boolean;
  publishVariant: PublishVariant;
  publishLabel: string;
  releaseLabel: string;
  onClosePublishDialog: () => void;
  onConfirmPublish: () => void;
  onPublishVariantChange: (v: PublishVariant) => void;
}

export function SkillPublicationActions(props: SkillPublicationActionsProps): JSX.Element {
  return <CatalogPublicationActions kind="skill" {...props} />;
}
