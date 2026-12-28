import { Alert, Button, Card, Space, Spin, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { HumanFormViewer, isHumanForm, useAuth } from '@shared/index';
import { useGateClarification } from '../hooks/useGateClarification';

interface GateClarificationPanelProps {
  gateId: string;
  runId?: string | null;
  active?: boolean;
  onAnswered?: () => void;
  onDraftChange?: (id: string, text: string) => void;
}

export function GateClarificationPanel(props: GateClarificationPanelProps): JSX.Element {
  const { user } = useAuth();
  const identity = JSON.stringify([user?.id ?? user?.username, props.runId, props.gateId]);
  return <ClarificationForm key={identity} {...props} />;
}

function ClarificationForm({ gateId, runId, active = true, onAnswered, onDraftChange }: GateClarificationPanelProps): JSX.Element {
  const { t } = useTranslation();
  const { roleCatalog } = useAuth();
  const { gate, form, canAnswer, readError, submitError, submitting, updateDraft, submit } =
    useGateClarification(gateId, runId, active, onAnswered, () => onDraftChange?.(gateId, ''));

  function edit(next: string) {
    updateDraft(next);
    if (!onDraftChange) return;
    const values = isHumanForm(next)?.fields?.flatMap(field => {
      const value = Array.isArray(field.value) ? field.value.join(', ') : String(field.value ?? '');
      return value ? [`${field.label || field.id} — ${value}`] : [];
    });
    onDraftChange(gateId, values?.join('\n') ?? '');
  }

  if (readError) {
    return <Alert type="error" showIcon message={t('clarification.loadFailed')} description={readError.message} />;
  }
  if (!gate) return <Spin />;

  const role = roleCatalog?.roles.find(({ id }) => id === gate.assignee_role)?.label ?? gate.assignee_role;
  const answeredAt = gate.answered_at ? new Date(gate.answered_at).toLocaleString() : null;
  return (
    <section className="gate-clarification" aria-label={t('clarification.title')} data-testid="ai-clarification-panel">
      <header className="gate-clarification__header">
        <Card className="human-approval-summary" styles={{ body: { padding: 0 } }}>
          <div className="human-approval-summary-row">
            <Space className="gate-clarification__context">
              <Typography.Text type="secondary">
                {t('clarification.node', { node: gate.node_id })}{role && ` · ${role}`}
              </Typography.Text>
            </Space>
            {canAnswer && form && (
              <div className="human-approval-summary-actions">
                <Button type="primary" loading={submitting} onClick={() => void submit()} data-testid="ai-clarification-answer">
                  {t('clarification.answer')}
                </Button>
              </div>
            )}
          </div>
        </Card>
      </header>
      {submitError && (
        <Alert className="gate-clarification__submit-error" type="error" showIcon message={t('clarification.answerFailed')}
          description={typeof submitError === 'string' ? submitError : submitError.message} />
      )}
      <div className="gate-clarification__body">
        {gate.workspace_cleared && <Alert type="warning" showIcon message={t('clarification.workspaceCleared')} />}
        {gate.continuation_queued && <Alert type="info" showIcon message={t('clarification.queued')} />}
        {form
          ? <HumanFormViewer formJson={form} onChange={canAnswer && !submitting ? edit : undefined} readOnly={!canAnswer} allowCustomAnswers />
          : <Alert type="error" showIcon message={t('clarification.formUnavailable')} />}
        {gate.answered_by && (
          <Typography.Text type="secondary">
            {t('clarification.answeredBy', { user: gate.answered_by })}{answeredAt && ` · ${answeredAt}`}
          </Typography.Text>
        )}
      </div>
    </section>
  );
}
