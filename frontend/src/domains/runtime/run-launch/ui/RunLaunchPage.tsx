/**
 * RunLaunchPage — композитор страницы запуска прогона.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:506-914 (return JSX).
 *
 * Декомпозиция GOD-страницы (916 строк) на секции:
 *   - RepoSection:   проект/репозитории/branch-overrides/alias-mapping
 *   - FlowSection:   flow-select + artifacts repository
 *   - ParamsSection: feature_request, env-vars, publish/gate modes, work_branch, hooks
 *   - Flow Parameters (skills/subagents summary) — в левой колонке под Launch Parameters,
 *     как в v1 (RunLaunch.jsx:855-881). Раньше порт ошибочно уносил её в правую колонку.
 *   - ReviewSection: предпросмотр графа (правая колонка, только preview-card).
 *
 * Машиная граница ui→api: страница не делает apiRequest — только через useRunLaunch (→ api/).
 *
 * R9 DOM-контракт: классы `run-launch-page`, `run-launch-grid`, `run-launch-left`,
 * `run-launch-left-column`, `run-launch-form-card`, `run-launch-section`,
 * `run-launch-section-title`, `run-launch-section-params`, `run-launch-meta`,
 * `run-launch-param-section`, `run-launch-param-header`, `flow-preview-list`,
 * `run-launch-right`, `page-header`, `page-header-controls` сохранены дословно.
 * Кнопка Launch — внутри HeaderActionsPortal (как в v1).
 */

import { Button, Card, Col, Form, Row, Tag } from 'antd';
import { PlayCircleOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { HeaderActionsPortal } from '@app/shell';
import { useRunLaunch } from '../hooks';
import { RepoSection } from './RepoSection';
import { FlowSection } from './FlowSection';
import { ParamsSection } from './ParamsSection';
import { ReviewSection } from './ReviewSection';
import { RunModelSection } from './RunModelSection';

export function RunLaunchPage(): JSX.Element {
  const { t } = useTranslation();
  const vm = useRunLaunch();
  const { form, launching, canLaunch, handleLaunch, handleLaunchShortcut, launchConfig } = vm;

  return (
    <div className="run-launch-page">
      <HeaderActionsPortal>
        <div className="page-header page-header-controls">
          <Button
            type="primary"
            icon={<PlayCircleOutlined />}
            onClick={handleLaunch}
            loading={launching}
            disabled={!canLaunch}
          >
            {t('runLaunch.launchButton')}
          </Button>
        </div>
      </HeaderActionsPortal>
      <Row gutter={[16, 16]} className="run-launch-grid">
        <Col xs={24} lg={12} className="run-launch-left">
          <div className="run-launch-left-column">
            <Card className="run-launch-form-card">
              <Form layout="vertical" form={form} onKeyDown={handleLaunchShortcut}>
                <div className="run-launch-section">
                  <div className="run-launch-section-title">{t('runLaunch.launchParameters')}</div>
                  <RepoSection vm={vm} />
                  <FlowSection vm={vm} />
                  <RunModelSection vm={vm} />
                  <ParamsSection vm={vm} />
                </div>
                <div className="run-launch-section run-launch-section-params">
                  <div className="run-launch-section-title">{t('runLaunch.flowParameters')}</div>
                  <div className="run-launch-meta">
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>{t('runLaunch.expectedSkills')}</div>
                        <Tag>{(launchConfig?.skills || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.skills || []).length > 0
                          ? launchConfig.skills.map((skill) => `> ${skill}`).join('\n')
                          : '—'}
                      </div>
                    </div>
                    <div className="run-launch-param-section">
                      <div className="run-launch-param-header">
                        <div>{t('runLaunch.expectedSubagents')}</div>
                        <Tag>{(launchConfig?.subagents || []).length}</Tag>
                      </div>
                      <div className="mono flow-preview-list">
                        {(launchConfig?.subagents || []).length > 0
                          ? launchConfig.subagents.map((subagent) => `> ${subagent}`).join('\n')
                          : '—'}
                      </div>
                    </div>
                  </div>
                </div>
              </Form>
            </Card>
          </div>
        </Col>
        <Col xs={24} lg={12} className="run-launch-right">
          <ReviewSection vm={vm} />
        </Col>
      </Row>
    </div>
  );
}
