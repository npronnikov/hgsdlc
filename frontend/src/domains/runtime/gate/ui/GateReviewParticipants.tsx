import { Spin, Tooltip } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import type { GateReview, GateReviewSlot } from '../model/reviewTypes';
import { GateReviewAvatar, GateReviewIcon } from './GateReviewPrimitives';

export function GateReviewParticipants({ state, reviewerRoles, loading }: {
  state: GateReview | null;
  reviewerRoles: readonly string[];
  loading: boolean;
}) {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const initialActor = state?.cycle?.initiated_by_display_name?.trim() || state?.cycle?.initiated_by_username;
  const finalActor = state?.final_decision?.actor_type === 'HUMAN'
    ? state.final_decision.actor_display_name?.trim() || state.final_decision.actor_id : undefined;
  const initial = state?.phase === 'AWAITING_ASSIGNEE_DECISION' && !state.cycle;
  const people: { key: string; name: string; role: string; assignee?: boolean; status: GateReviewSlot['status']; label: string }[] = [];
  if (state) {
    const addRole = (key: string, role: string, status: GateReviewSlot['status'], actor?: string | null, assignee = false, decisionLabel?: string, candidateRoles: readonly string[] = [role]) => {
      const label = `${role}: ${decisionLabel || t(`gate.review.slot.${status}`)}`;
      if (actor) {
        people.push({ key, name: actor, role, assignee, status, label: `${label} · ${actor}` });
        return;
      }
      const candidates = state.role_candidates?.filter((person) => candidateRoles.includes(person.role)) ?? [];
      if (candidates.length) {
        for (const candidate of candidates) {
          const name = candidate.display_name?.trim() || candidate.username;
          people.push({ key: `${key}:${candidate.user_id}`, name, role: candidate.role, assignee, status,
            label: `${candidate.role}: ${decisionLabel || t(`gate.review.slot.${status}`)} · ${name}` });
        }
      } else people.push({ key, name: state.role_candidates ? t('gate.review.people.unassigned') : role, role, assignee, status, label });
    };
    const verdict = state.initial_verdict || state.final_decision?.verdict;
    const status = verdict === 'APPROVE' ? 'APPROVED' : verdict === 'REWORK' ? 'REWORK_REQUESTED' : initial ? 'PENDING' : 'IN_PROGRESS';
    const assigneeRoles = state.assignee_roles ?? [state.assignee_role];
    addRole('assignee', assigneeRoles.join(', '), status, initialActor || finalActor, true, state.initial_verdict
      ? `${t('gate.review.initialVerdict')}: ${t(`gate.review.verdict.${state.initial_verdict}`)}` : undefined, assigneeRoles);
    if (initial) for (const role of reviewerRoles) addRole(`planned:${role}`, role, 'PENDING');
    else for (const slot of state.slots) {
      const actor = slot.reviewer_display_name?.trim() || slot.reviewer_username;
      addRole(slot.id, slot.reviewer_role, slot.status, actor);
    }
  }
  const caption = initial ? t(reviewerRoles.length ? 'gate.review.people.assigneeFirst' : 'gate.review.people.oneDecision')
    : state?.phase === 'REVIEW_IN_PROGRESS' && state.cycle?.status === 'IN_PROGRESS'
      ? t('gate.review.people.onePerRole')
      : state?.phase === 'AWAITING_FINAL_ASSIGNEE_DECISION' && state.cycle?.status === 'RETURNED_TO_ASSIGNEE'
        ? t('gate.review.people.assigneeDecides') : '';
  return <section className="gate-review-people">
    <header className="gate-review-people-head">
      <h3>{t('gate.review.participants')}</h3>
      {caption && <p>{caption}</p>}
      {loading && <Spin size="small" />}
    </header>
    <ul aria-label={t('gate.review.participants')}>
      {people.map((person) => <li className="gate-review-person" key={person.key}>
        <GateReviewAvatar name={person.name} />
        <div className="gate-review-person-copy"><strong>{person.name}</strong>
          <div>{person.role} · {t(person.assignee ? 'gate.review.people.assignee' : 'gate.review.people.reviewer')}</div>
        </div>
        <Tooltip open={visible ? undefined : false} title={t(`gate.review.slot.${person.status}`)} trigger={['hover', 'focus']}>
          <span className="gate-review-person-status" role="img" aria-label={person.label} tabIndex={0} data-status={person.status}>
            <GateReviewIcon name={person.status === 'APPROVED' ? 'check' : person.status === 'REWORK_REQUESTED' ? 'close' : 'clock'} />
          </span>
        </Tooltip>
      </li>)}
    </ul>
  </section>;
}
