import { Alert, AutoComplete, Select } from 'antd';
import type { TextAreaRef } from 'antd/es/input/TextArea';
import { BranchesOutlined, ThunderboltOutlined } from '@ant-design/icons';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRepoBranches } from '../hooks';
import { QUICK_PROMPTS, type RepoChatMode, type RepoChatModel, type RepoChatProject } from '../model';
import { RepoChatComposer } from './RepoChatComposer';

export interface RepoChatStartRequest {
  projectId: string;
  repositoryAlias: string;
  baseBranch?: string;
  message: string;
  mode: RepoChatMode;
  model?: string;
}

export interface RepoChatStartProps {
  projects: RepoChatProject[];
  models: RepoChatModel[];
  defaultModelId: string | null;
  loading: boolean;
  creating: boolean;
  onStart: (request: RepoChatStartRequest) => void;
}

const PROJECT_KEY = 'hg-repo-chat-project';

/** Стартовое окно: проект, репозиторий, базовая ветка, быстрые задачи и композер первого сообщения. */
export function RepoChatStart({ projects, models, defaultModelId, loading, creating, onStart }: RepoChatStartProps): JSX.Element {
  const { t } = useTranslation();
  const composerRef = useRef<TextAreaRef>(null);
  const [projectId, setProjectId] = useState<string | undefined>();
  const [alias, setAlias] = useState<string | undefined>();
  const [branch, setBranch] = useState('');
  const [text, setText] = useState('');
  const [model, setModel] = useState<string | undefined>();
  const [mode, setMode] = useState<RepoChatMode>('edit');

  useEffect(() => {
    if (projectId || projects.length === 0) return;
    const remembered = window.localStorage.getItem(PROJECT_KEY);
    setProjectId(projects.find((project) => project.id === remembered)?.id ?? projects[0]?.id);
  }, [projectId, projects]);

  const modelChosen = useRef(false);

  // модель по умолчанию подставляется, пока пользователь не выбрал сам (в том числе «без модели»)
  useEffect(() => {
    if (!modelChosen.current && !model && defaultModelId) setModel(defaultModelId);
  }, [defaultModelId, model]);

  const chooseModel = (next: string | undefined): void => {
    modelChosen.current = true;
    setModel(next);
  };

  const project = projects.find((item) => item.id === projectId);
  const repositories = useMemo(
    () => (project?.repositories ?? []).filter((repo): repo is { alias: string; default_branch?: string } => Boolean(repo.alias)),
    [project],
  );
  useEffect(() => {
    setAlias(repositories[0]?.alias);
    setBranch('');
  }, [repositories]);
  const repository = repositories.find((repo) => repo.alias === alias);
  const remote = useRepoBranches(projectId, alias);
  // главная ветка подставляется сразу после выбора проекта/репозитория; её можно заменить или очистить
  useEffect(() => {
    if (remote.defaultBranch) setBranch(remote.defaultBranch);
  }, [remote.defaultBranch, projectId, alias]);

  const blocker = !project
    ? t('repoChat.blockers.project')
    : !project.scm_provider_id
      ? t('repoChat.blockers.provider')
      : !repository
        ? t('repoChat.blockers.repository')
        : null;

  const focusComposer = (): void => {
    window.setTimeout(() => composerRef.current?.focus({ cursor: 'end' }), 0);
  };

  const send = (): void => {
    if (blocker || !project || !repository || !text.trim()) return;
    window.localStorage.setItem(PROJECT_KEY, project.id);
    onStart({
      projectId: project.id,
      repositoryAlias: repository.alias,
      baseBranch: branch.trim() || undefined,
      message: text.trim(),
      mode,
      model,
    });
  };

  return (
    <div className="repo-chat-start">
      <div className="repo-chat-hero">
        <div className="repo-chat-heading">
          <div className="repo-chat-logo" aria-hidden>
            <ThunderboltOutlined />
          </div>
          <h1>{t('repoChat.title')}</h1>
        </div>
        <p className="repo-chat-lead">{t('repoChat.lead')}</p>

        <div className="repo-chat-pills">
          <div className="repo-chat-pill">
            <span className="repo-chat-pill-label">{t('repoChat.project')}</span>
            <Select
              variant="borderless"
              showSearch
              optionFilterProp="label"
              popupMatchSelectWidth={false}
              loading={loading}
              aria-label={t('repoChat.project')}
              placeholder={t('repoChat.projectPlaceholder')}
              value={projectId}
              onChange={setProjectId}
              options={projects.map((item) => ({ value: item.id, label: item.name || item.id }))}
            />
          </div>
          {repositories.length > 1 && (
            <div className="repo-chat-pill">
              <span className="repo-chat-pill-label">{t('repoChat.repository')}</span>
              <Select
                variant="borderless"
                popupMatchSelectWidth={false}
                aria-label={t('repoChat.repository')}
                value={alias}
                onChange={setAlias}
                options={repositories.map((repo) => ({ value: repo.alias, label: repo.alias }))}
              />
            </div>
          )}
          <div className="repo-chat-pill">
            <BranchesOutlined className="repo-chat-pill-icon" aria-hidden />
            <span className="repo-chat-pill-label">{t('repoChat.branch')}</span>
            <AutoComplete
              variant="borderless"
              className="repo-chat-branch-input mono"
              aria-label={t('repoChat.branch')}
              placeholder={remote.defaultBranch || repository?.default_branch || 'main'}
              value={branch}
              onChange={(next: string) => setBranch(next ?? '')}
              allowClear
              popupMatchSelectWidth={false}
              options={remote.branches
                .filter((name) => name.toLowerCase().includes(branch.trim().toLowerCase()))
                .map((name) => ({ value: name, label: name }))}
              notFoundContent={remote.loading ? t('repoChat.branchesLoading') : null}
            />
          </div>
        </div>

        {!loading && projects.length === 0 && (
          <Alert type="info" showIcon message={t('repoChat.noProjects')} />
        )}
        {project && !project.scm_provider_id && (
          <Alert type="warning" showIcon message={t('repoChat.blockers.provider')} />
        )}

        <div className="repo-chat-cards">
          {QUICK_PROMPTS.map((prompt) => (
            <button
              key={prompt.id}
              type="button"
              className="repo-chat-card"
              onClick={() => {
                setText(t(prompt.textKey));
                focusComposer();
              }}
            >
              <span className="repo-chat-card-title">{t(prompt.titleKey)}</span>
              <span className="repo-chat-card-description">{t(prompt.descriptionKey)}</span>
            </button>
          ))}
        </div>
      </div>

      <RepoChatComposer
        ref={composerRef}
        value={text}
        onChange={setText}
        onSend={send}
        mode={mode}
        onModeChange={setMode}
        model={model}
        onModelChange={chooseModel}
        models={models}
        blocker={blocker}
        busy={creating}
      />
    </div>
  );
}
