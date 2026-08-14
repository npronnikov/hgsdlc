import { useState } from 'react';
import { Alert, Button, Modal, Spin, Typography } from 'antd';
import { CopyOutlined } from '@ant-design/icons';
import ReactMarkdown from 'react-markdown';
import { useTranslation } from 'react-i18next';
import { apiRequest, message } from '@shared/index';

/**
 * Перенос версия-модала из frontend/src/components/AppShell.jsx:601-660. Загружает
 * /system/version, показывает release notes через ReactMarkdown, копирует commit hash.
 * Вынесен в отдельный модуль для разрезания AppShell (R1: мягкий потолок 400 строк).
 */

const { Title } = Typography;

interface AppVersion {
  version?: string;
  nightly?: boolean;
  commit_sha?: string;
  commit_sha_short?: string;
  release_notes?: string;
  [key: string]: unknown;
}

export interface VersionModalProps {
  open: boolean;
  onClose: () => void;
}

export function VersionModal({ open, onClose }: VersionModalProps): JSX.Element {
  const { t } = useTranslation();
  const [appVersion, setAppVersion] = useState<AppVersion | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<unknown>(null);
  const [commitCopied, setCommitCopied] = useState(false);

  const loadAppVersion = async (): Promise<void> => {
    setLoading(true);
    setError(null);
    try {
      const data = await apiRequest<AppVersion>('/system/version');
      setAppVersion(data);
    } catch (err) {
      setAppVersion(null);
      setError(err);
      message.errorFrom(err, t('version.loadFailed'));
    } finally {
      setLoading(false);
    }
  };

  const openModal = (): void => {
    setCommitCopied(false);
    if (!appVersion && !loading) {
      void loadAppVersion();
    }
  };

  const copyCommitHash = async (): Promise<void> => {
    const commitSha = appVersion?.commit_sha;
    if (!commitSha || commitSha === 'unknown') {
      return;
    }
    try {
      await navigator.clipboard.writeText(commitSha);
      setCommitCopied(true);
      message.success(t('version.commitHashCopied'));
    } catch (err) {
      message.errorFrom(err, t('version.commitCopyFailed'));
    }
  };

  // Загрузка по первому open'у. useEffect не подходит: open переключается через
  // родителя, и мы хотим грузить ровно один раз при первом открытии.
  if (open && !appVersion && !loading && error === null) {
    void loadAppVersion();
  }

  return (
    <Modal
      title={t('version.modalTitle')}
      open={open}
      onCancel={onClose}
      footer={null}
      width={720}
      className="app-version-modal"
      afterOpenChange={(visible) => { if (visible) openModal(); }}
    >
      {loading ? (
        <div className="app-version-loading">
          <Spin />
        </div>
      ) : error ? (
        <Alert
          type="error"
          showIcon
          message={t('version.loadFailed')}
          action={(
            <Button size="small" onClick={() => void loadAppVersion()}>
              {t('common.retry')}
            </Button>
          )}
        />
      ) : appVersion ? (
        <div className="app-version-content">
          <section className="app-version-summary" aria-label={t('version.appVersionSectionAria')}>
            <div className="app-version-field">
              <span className="app-version-label">{t('version.application')}</span>
              <strong>{appVersion.version || t('common.unknown')}</strong>
            </div>
            <div className="app-version-field">
              <span className="app-version-label">{t('version.nightly')}</span>
              <strong>{appVersion.nightly ? t('common.yes') : t('common.no')}</strong>
            </div>
            <div className="app-version-field app-version-commit">
              <span className="app-version-label">{t('version.buildCommit')}</span>
              <div className="app-version-commit-line">
                <code>{appVersion.commit_sha_short || t('common.unknown')}</code>
                <Button
                  type="text"
                  size="small"
                  icon={<CopyOutlined />}
                  aria-label={t('version.copyCommitHashAria')}
                  onClick={() => void copyCommitHash()}
                  disabled={!appVersion.commit_sha || appVersion.commit_sha === 'unknown'}
                >
                  {commitCopied ? t('common.copied') : t('common.copy')}
                </Button>
              </div>
            </div>
          </section>
          <section className="app-version-release-notes" aria-label={t('version.releaseNotesSectionAria')}>
            <Title level={5}>{t('version.releaseNotesTitle')}</Title>
            <div className="app-version-markdown">
              <ReactMarkdown>{appVersion.release_notes || t('version.noReleaseNotes')}</ReactMarkdown>
            </div>
          </section>
        </div>
      ) : null}
    </Modal>
  );
}
