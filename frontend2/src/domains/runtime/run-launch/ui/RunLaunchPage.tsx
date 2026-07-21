/**
 * RunLaunchPage — композитор страницы запуска прогона.
 * Порт 1:1 из frontend/src/pages/RunLaunch.jsx:506-914 (return JSX).
 *
 * Декомпозиция GOD-страницы (916 строк) на 3 секции:
 *   - RepoSection:   проект/репозитории/branch-overrides/alias-mapping
 *   - FlowSection:   flow-select + artifacts repository
 *   - ParamsSection: feature_request, env-vars, publish/gate modes, work_branch, hooks
 *   - ReviewSection: предпросмотр графа + summary skills/subagents
 *
 * Машиная граница ui→api: страница не делает apiRequest — только через useRunLaunch (→ api/).
 *
 * R9 DOM-контракт: классы `run-launch-page`, `run-launch-grid`, `run-launch-left`,
 * `run-launch-left-column`, `run-launch-form-card`, `run-launch-section`,
 * `run-launch-section-title`, `run-launch-right`, `page-header`, `page-header-controls`
 * сохранены дословно. Кнопка Launch — внутри HeaderActionsPortal (как в v1).
 */

import { Button, Card, Col, Form, Row } from 'antd';
import { PlayCircleOutlined } from '@ant-design/icons';
import { HeaderActionsPortal } from '@app/shell';
import { useRunLaunch } from '../hooks';
import { RepoSection } from './RepoSection';
import { FlowSection } from './FlowSection';
import { ParamsSection } from './ParamsSection';
import { ReviewSection } from './ReviewSection';

export function RunLaunchPage(): JSX.Element {
  const vm = useRunLaunch();
  const { form, launching, canLaunch, handleLaunch, handleLaunchShortcut } = vm;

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
            Launch
          </Button>
        </div>
      </HeaderActionsPortal>
      <Row gutter={[16, 16]} className="run-launch-grid">
        <Col xs={24} lg={12} className="run-launch-left">
          <div className="run-launch-left-column">
            <Card className="run-launch-form-card">
              <Form layout="vertical" form={form} onKeyDown={handleLaunchShortcut}>
                <div className="run-launch-section">
                  <div className="run-launch-section-title">Launch Parameters</div>
                  <RepoSection vm={vm} />
                  <FlowSection vm={vm} />
                  <ParamsSection vm={vm} />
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
