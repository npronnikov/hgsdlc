/**
 * SubagentPublicationActions — тонкая обёртка над CatalogPublicationActions для subagent.
 *
 * Сохраняет исходный контракт SubagentPublicationActionsProps (consumers не править).
 */

import { CatalogPublicationActions } from './CatalogPublicationActions';
import type { PublishVariant } from '../model/types';

export interface SubagentPublicationActionsProps {
  publishedPrUrl: string;
  canManageCatalog: boolean;
  isEditing: boolean;
  currentStatus: string;
  canEditCurrentDraft: boolean;
  canWithdrawPublication: boolean;
  onWithdrawPublication: () => void;
  scope: string;
  saving: boolean;
  nextDraftVersion: string;
  onCreateNewVersion: () => void;
  onBeginEdit: () => void;
  onPublishTeam: () => void;
  onOpenPublishDialog: () => void;
  onCancel: () => void;
  onSave: () => void;
  publishDialogOpen: boolean;
  publishVariant: PublishVariant;
  publishVersion: string;
  releaseVersion: string;
  onClosePublishDialog: () => void;
  onConfirmPublish: () => void;
  onPublishVariantChange: (v: PublishVariant) => void;
}

export function SubagentPublicationActions(props: SubagentPublicationActionsProps): JSX.Element {
  return <CatalogPublicationActions kind="subagent" {...props} />;
}
