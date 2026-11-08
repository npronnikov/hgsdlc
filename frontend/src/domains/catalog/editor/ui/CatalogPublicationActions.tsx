/**
 * CatalogPublicationActions — generic блок публикации/редактирования/draft.
 *
 * Объединение SkillPublicationActions и SubagentPublicationActions. Действия в режиме
 * просмотра собраны в меню Actions, если их несколько; единственное действие
 * показывается основной кнопкой. Кнопки редактирования остаются в заголовке:
 *   - subagent показывает Open PR action (если задан publishedPrUrl);
 *   - subagent показывает Cancel button в editing-mode;
 *   - skill показывает Delete draft button;
 *   - publish-вариант-метки: skill использует готовые publishLabel/releaseLabel строки;
 *     subagent собирает строку из publishVersion/releaseVersion + префиксов.
 *
 * UI-only.
 */

import { Button, Dropdown, Modal, Select, Space, Typography, type MenuProps } from 'antd';
import {
  DeleteOutlined,
  DownOutlined,
  EditOutlined,
  GithubOutlined,
  HolderOutlined,
  LoadingOutlined,
  PlusOutlined,
  UploadOutlined,
} from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { PublishVariant } from '../model/types';
import type { CatalogResourceKind } from '../hooks/useCatalogEditor';

const { Text } = Typography;

type HeaderAction = {
  key: string;
  label: string;
  icon?: JSX.Element;
  disabled?: boolean;
  danger?: boolean;
  href?: string;
};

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
  const actions: HeaderAction[] = !isEditing ? [
    ...(publishedPrUrl ? [{
      key: 'open-pr', icon: <GithubOutlined />,
      label: t('catalog.openPr'), href: publishedPrUrl,
    }] : []),
    ...(canManageCatalog && currentStatus === 'draft' ? [{
      key: 'edit', icon: <EditOutlined />, label: t('common.edit'), disabled: !canEditCurrentDraft,
    }, {
      key: 'publish', icon: saving ? <LoadingOutlined spin /> : <UploadOutlined />,
      label: t(scope === 'team' ? 'catalog.publish' : 'catalog.requestPublication'),
      disabled: !canEditCurrentDraft || saving,
    }] : []),
    ...(canManageCatalog && currentStatus === 'draft' && canWithdrawPublication ? [{
      key: 'withdraw', label: t('catalog.withdrawPublication'),
    }] : []),
    ...(isSkill && canManageCatalog && currentStatus === 'draft' && canDeleteDraft ? [{
      key: 'delete-draft', icon: <DeleteOutlined />, label: t('catalog.deleteDraft'), danger: true,
    }] : []),
    ...(canManageCatalog && currentStatus !== 'draft' ? [{
      key: 'create-version', icon: <PlusOutlined />,
      label: t('catalog.createNewVersion', { version: nextDraftVersion }),
    }] : []),
  ] : [];
  const singleAction = actions.length === 1 ? actions[0] : undefined;
  const menuItems: MenuProps['items'] = actions.map(({ href, ...action }) => ({
    ...action,
    label: href
      ? <a href={href} target="_blank" rel="noreferrer">{action.label}</a>
      : action.label,
  }));
  const onAction = (key: string): void => {
    if (key === 'edit') onBeginEdit();
    else if (key === 'publish') {
      if (scope === 'team') onPublishTeam();
      else onOpenPublishDialog();
    } else if (key === 'withdraw') onWithdrawPublication?.();
    else if (key === 'delete-draft') onDeleteDraft?.();
    else if (key === 'create-version') onCreateNewVersion();
  };

  return (
    <>
      <div className="page-header page-header-controls">
        <Space>
          {singleAction ? (
            <Button
              type="primary"
              icon={singleAction.icon}
              disabled={singleAction.disabled}
              danger={singleAction.danger}
              href={singleAction.href}
              target={singleAction.href ? '_blank' : undefined}
              rel={singleAction.href ? 'noreferrer' : undefined}
              onClick={singleAction.href ? undefined : () => onAction(singleAction.key)}
            >
              {singleAction.label}
            </Button>
          ) : actions.length > 1 && (
            <Dropdown trigger={['click']} menu={{ items: menuItems, onClick: ({ key }) => onAction(key) }}>
              <Button type="primary" icon={<HolderOutlined aria-hidden="true" />}>
                {t('common.actions')} <DownOutlined />
              </Button>
            </Dropdown>
          )}
          {isEditing && publishedPrUrl && (
            <Button href={publishedPrUrl} target="_blank" rel="noreferrer">{t('catalog.openPr')}</Button>
          )}
          {canManageCatalog && isEditing && (
            <>
              {!isSkill && <Button onClick={onCancel}>{t('common.cancel')}</Button>}
              <Button type="primary" onClick={onSave} loading={saving}>{t('common.save')}</Button>
            </>
          )}
        </Space>
      </div>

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
