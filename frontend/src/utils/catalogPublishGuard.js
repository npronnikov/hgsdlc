import { Modal } from 'antd';

export function hasPublishedOrganizationConflict(versions = []) {
  return versions.some((item) => {
    const status = String(item?.status || '').toLowerCase();
    const scope = String(item?.scope || 'organization').toLowerCase();
    return status === 'published' && scope === 'organization';
  });
}

export function buildOrganizationReplacementConfirmText(entityLabel, entityId) {
  return `A published organization ${entityLabel} with ID "${entityId}" already exists. Publishing the team ${entityLabel} with the same ID may replace it as the current catalog version. Continue?`;
}

export function confirmOrganizationReplacement(entityLabel, entityId) {
  return new Promise((resolve) => {
    Modal.confirm({
      title: `Confirm ${entityLabel} replacement`,
      content: buildOrganizationReplacementConfirmText(entityLabel, entityId),
      okText: 'Confirm replacement',
      cancelText: 'Cancel',
      onOk: () => resolve(true),
      onCancel: () => resolve(false),
    });
  });
}
