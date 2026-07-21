/**
 * CatalogPublicationActions — generic блок публикации/редактирования/draft.
 *
 * Объединение SkillPublicationActions и SubagentPublicationActions. Базовый layout
 * (Edit/Publish/Request publication/Create new version/Save/Cancel) одинаковый; различия:
 *   - subagent показывает Open PR button (если задан publishedPrUrl);
 *   - subagent показывает Cancel button в editing-mode;
 *   - skill показывает Delete draft button;
 *   - publish-вариант-метки: skill использует готовые publishLabel/releaseLabel строки;
 *     subagent собирает строку из publishVersion/releaseVersion + префиксов.
 *
 * Контракт сохранён (R9: data-testid/className 1:1).
 *
 * UI-only.
 */

import { Button, Modal, Select, Space, Typography } from 'antd';
import type { PublishVariant } from '../model/types';
import type { CatalogResourceKind } from '../hooks/useCatalogEditor';

const { Text } = Typography;

export interface CatalogPublicationActionsProps {
  kind: CatalogResourceKind;
  // права/статус
  canManageCatalog: boolean;
  isEditing: boolean;
  currentStatus: string;
  canEditCurrentDraft: boolean;
  scope: string;
  // subagent-only
  publishedPrUrl?: string;
  saving?: boolean;
  // skill-only
  canDeleteDraft?: boolean;
  // create-new-version
  nextDraftVersion: string;
  onCreateNewVersion: () => void;
  // edit existing draft
  onBeginEdit: () => void;
  // publish
  onPublishTeam: () => void;
  onOpenPublishDialog: () => void;
  // delete draft (skill)
  onDeleteDraft?: () => void;
  // cancel (subagent)
  onCancel?: () => void;
  // save
  onSave: () => void;
  // publish dialog
  publishDialogOpen: boolean;
  publishVariant: PublishVariant;
  publishLabel?: string;
  releaseLabel?: string;
  publishVersion?: string;
  releaseVersion?: string;
  onClosePublishDialog: () => void;
  onConfirmPublish: () => void;
  onPublishVariantChange: (v: PublishVariant) => void;
}

export function CatalogPublicationActions(props: CatalogPublicationActionsProps): JSX.Element {
  const {
    kind,
    canManageCatalog,
    isEditing,
    currentStatus,
    canEditCurrentDraft,
    scope,
    publishedPrUrl,
    saving,
    canDeleteDraft,
    nextDraftVersion,
    onCreateNewVersion,
    onBeginEdit,
    onPublishTeam,
    onOpenPublishDialog,
    onDeleteDraft,
    onCancel,
    onSave,
    publishDialogOpen,
    publishVariant,
    publishLabel,
    releaseLabel,
    publishVersion,
    releaseVersion,
    onClosePublishDialog,
    onConfirmPublish,
    onPublishVariantChange,
  } = props;
  const isSkill = kind === 'skill';

  // Publish-вариант опции: skill использует готовые строки label, subagent — собирает.
  const minorLabel = publishLabel ?? `Publish version -> ${publishVersion ?? ''}`;
  const majorLabel = releaseLabel ?? `Breaking update -> ${releaseVersion ?? ''}`;

  return (
    <>
      {isSkill ? (
        <Space>
          {canManageCatalog && !isEditing && (
            currentStatus === 'draft' ? (
              <>
                <Button type="default" onClick={onBeginEdit} disabled={!canEditCurrentDraft}>Edit</Button>
                {scope === 'team' ? (
                  <Button
                    color="primary"
                    variant="outlined"
                    onClick={onPublishTeam}
                    disabled={!canEditCurrentDraft}
                  >
                    Publish
                  </Button>
                ) : (
                  <Button color="primary" variant="outlined" onClick={onOpenPublishDialog} disabled={!canEditCurrentDraft}>
                    Request publication
                  </Button>
                )}
                {canDeleteDraft && (
                  <Button danger type="default" onClick={onDeleteDraft}>Delete draft</Button>
                )}
              </>
            ) : (
              <Button type="primary" onClick={onCreateNewVersion}>
                {`Create new version ${nextDraftVersion}`}
              </Button>
            )
          )}
          {canManageCatalog && isEditing && (
            <>
              <Button type="primary" onClick={onSave}>Save</Button>
            </>
          )}
        </Space>
      ) : (
        <div className="page-header page-header-controls">
          <Space wrap>
            {publishedPrUrl && (
              <Button href={publishedPrUrl} target="_blank" rel="noreferrer">Open PR</Button>
            )}
          </Space>
          <Space wrap>
            {canManageCatalog && !isEditing && (
              currentStatus === 'draft' ? (
                <>
                  <Button type="default" onClick={onBeginEdit} disabled={!canEditCurrentDraft}>
                    Edit
                  </Button>
                  {scope === 'team' ? (
                    <Button
                      color="primary"
                      variant="outlined"
                      disabled={!canEditCurrentDraft}
                      loading={saving}
                      onClick={onPublishTeam}
                    >
                      Publish
                    </Button>
                  ) : (
                    <Button
                      color="primary"
                      variant="outlined"
                      onClick={onOpenPublishDialog}
                      disabled={!canEditCurrentDraft}
                    >
                      Request publication
                    </Button>
                  )}
                </>
              ) : (
                <Button type="primary" onClick={onCreateNewVersion}>
                  {`Create new version ${nextDraftVersion}`}
                </Button>
              )
            )}
            {canManageCatalog && isEditing && (
              <>
                <Button onClick={onCancel}>Cancel</Button>
                <Button type="primary" onClick={onSave} loading={saving}>Save</Button>
              </>
            )}
          </Space>
        </div>
      )}

      {isSkill ? (
        <Modal
          title="Request publication"
          open={publishDialogOpen}
          onCancel={onClosePublishDialog}
          onOk={onConfirmPublish}
          okText="Request"
          cancelText="Cancel"
        >
          <div className="dialog-form-stack">
            <div className="dialog-field">
              <Text className="muted">Version strategy</Text>
              <Select
                className="dialog-input"
                value={publishVariant}
                onChange={onPublishVariantChange}
                options={[
                  { value: 'minor', label: minorLabel },
                  { value: 'major', label: majorLabel },
                ]}
              />
            </div>
          </div>
        </Modal>
      ) : (
        <Modal
          title="Request publication"
          open={publishDialogOpen}
          onCancel={onClosePublishDialog}
          onOk={onConfirmPublish}
          confirmLoading={saving}
          okText="Request publication"
        >
          <Space direction="vertical" style={{ width: '100%' }}>
            <Select
              value={publishVariant}
              onChange={onPublishVariantChange}
              options={[
                { value: 'minor', label: `Publish version -> ${publishVersion ?? ''}` },
                { value: 'major', label: `Breaking update -> ${releaseVersion ?? ''}` },
              ]}
              style={{ width: '100%' }}
            />
            <Text type="secondary">Organization scope creates a catalog PR; team scope is published directly for privileged users.</Text>
          </Space>
        </Modal>
      )}
    </>
  );
}
