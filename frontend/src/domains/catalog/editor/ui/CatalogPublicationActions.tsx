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
import { useTranslation } from 'react-i18next';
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
  // отзыв собственной заявки на публикацию (pending_approval)
  canWithdrawPublication?: boolean;
  onWithdrawPublication?: () => void;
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
    canWithdrawPublication,
    onWithdrawPublication,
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
  const { t } = useTranslation();
  const isSkill = kind === 'skill';

  // Publish-вариант опции: skill использует готовые строки label, subagent — собирает.
  const minorLabel = publishLabel ?? t('catalog.publishVersionLabel', { version: publishVersion ?? '' });
  const majorLabel = releaseLabel ?? t('catalog.breakingUpdateLabel', { version: releaseVersion ?? '' });

  return (
    <>
      {isSkill ? (
        <Space>
          {canManageCatalog && !isEditing && (
            currentStatus === 'draft' ? (
              <>
                <Button type="default" onClick={onBeginEdit} disabled={!canEditCurrentDraft}>{t('common.edit')}</Button>
                {scope === 'team' ? (
                  <Button
                    color="primary"
                    variant="outlined"
                    onClick={onPublishTeam}
                    disabled={!canEditCurrentDraft}
                  >
                    {t('catalog.publish')}
                  </Button>
                ) : (
                  <Button color="primary" variant="outlined" onClick={onOpenPublishDialog} disabled={!canEditCurrentDraft}>
                    {t('catalog.requestPublication')}
                  </Button>
                )}
                {canWithdrawPublication && (
                  <Button type="default" onClick={onWithdrawPublication}>
                    {t('catalog.withdrawPublication')}
                  </Button>
                )}
                {canDeleteDraft && (
                  <Button danger type="default" onClick={onDeleteDraft}>{t('catalog.deleteDraft')}</Button>
                )}
              </>
            ) : (
              <Button type="primary" onClick={onCreateNewVersion}>
                {t('catalog.createNewVersion', { version: nextDraftVersion })}
              </Button>
            )
          )}
          {canManageCatalog && isEditing && (
            <>
              <Button type="primary" onClick={onSave}>{t('common.save')}</Button>
            </>
          )}
        </Space>
      ) : (
        <div className="page-header page-header-controls">
          <Space wrap>
            {publishedPrUrl && (
              <Button href={publishedPrUrl} target="_blank" rel="noreferrer">{t('catalog.openPr')}</Button>
            )}
          </Space>
          <Space wrap>
            {canManageCatalog && !isEditing && (
              currentStatus === 'draft' ? (
                <>
                  <Button type="default" onClick={onBeginEdit} disabled={!canEditCurrentDraft}>
                    {t('common.edit')}
                  </Button>
                  {scope === 'team' ? (
                    <Button
                      color="primary"
                      variant="outlined"
                      disabled={!canEditCurrentDraft}
                      loading={saving}
                      onClick={onPublishTeam}
                    >
                      {t('catalog.publish')}
                    </Button>
                  ) : (
                    <Button
                      color="primary"
                      variant="outlined"
                      onClick={onOpenPublishDialog}
                      disabled={!canEditCurrentDraft}
                    >
                      {t('catalog.requestPublication')}
                    </Button>
                  )}
                  {canWithdrawPublication && (
                    <Button type="default" onClick={onWithdrawPublication}>
                      {t('catalog.withdrawPublication')}
                    </Button>
                  )}
                </>
              ) : (
                <Button type="primary" onClick={onCreateNewVersion}>
                  {t('catalog.createNewVersion', { version: nextDraftVersion })}
                </Button>
              )
            )}
            {canManageCatalog && isEditing && (
              <>
                <Button onClick={onCancel}>{t('common.cancel')}</Button>
                <Button type="primary" onClick={onSave} loading={saving}>{t('common.save')}</Button>
              </>
            )}
          </Space>
        </div>
      )}

      {isSkill ? (
        <Modal
          title={t('catalog.requestPublication')}
          open={publishDialogOpen}
          onCancel={onClosePublishDialog}
          onOk={onConfirmPublish}
          okText={t('catalog.request')}
          cancelText={t('common.cancel')}
        >
          <div className="dialog-form-stack">
            <div className="dialog-field">
              <Text className="muted">{t('catalog.versionStrategy')}</Text>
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
          title={t('catalog.requestPublication')}
          open={publishDialogOpen}
          onCancel={onClosePublishDialog}
          onOk={onConfirmPublish}
          confirmLoading={saving}
          okText={t('catalog.requestPublication')}
        >
          <Space direction="vertical" style={{ width: '100%' }}>
            <Select
              value={publishVariant}
              onChange={onPublishVariantChange}
              options={[
                { value: 'minor', label: minorLabel },
                { value: 'major', label: majorLabel },
              ]}
              style={{ width: '100%' }}
            />
            <Text type="secondary">{t('catalog.scopePublishHint')}</Text>
          </Space>
        </Modal>
      )}
    </>
  );
}
