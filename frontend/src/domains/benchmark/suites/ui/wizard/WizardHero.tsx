/**
 * Hero-скелет «Собранный эксперимент» мастера (01-mockup-spec §9.3): индикатор
 * черновик/готов, имя, K × M = N, wizBar-скелет строки реестра, слоты кандидатов
 * 2 в ряд, вердикт-строка словами-ссылками + инлайн-подтверждение, hero-cond.
 */

import { Fragment } from 'react';
import { useTranslation } from 'react-i18next';
import { candColor, candGlyph, gatesI18nKey } from '../../model/constants';
import { autoKey } from '../../model/derived';
import { type UseWizardResult, type WizardHoleId, MAX_VARIANTS } from '../../hooks/useWizard';
import type { GatesMode } from '../../model/types';
import { ALink } from '../ALink';

interface WizardHeroProps {
  vm: UseWizardResult;
  login: string;
  now: string;
  onCancel: () => void;
  onSubmit: () => void;
  onFocusTarget: (id: WizardHoleId | 'pins') => void;
}

export function WizardHero({ vm, login, now, onCancel, onSubmit, onFocusTarget }: WizardHeroProps) {
  const { t } = useTranslation();
  const {
    name,
    nameTouched,
    variants,
    gates,
    judgeFlow,
    projectId,
    projects,
    judgeOptions,
    flowOptions,
    modelOptions,
    taskMap,
    taskIds,
    K,
    M,
    runs,
    merged,
    holes,
    dupIdx,
    dupPin,
    ready,
    confirming,
    submitting,
    changeName,
    setVariantLabel,
    setVariantFlow,
    setVariantModel,
    addVariant,
    removeVariant,
    setGates,
    setJudgeFlow,
    changeProject,
    askConfirm,
    cancelConfirm,
  } = vm;

  const holesNode =
    holes.length > 0 ? (
      <span>
        <span className="need">{t('bench.wizard.need')}</span>{' '}
        {holes.map((h, i) => (
          <Fragment key={h.id}>
            {i > 0 && ' · '}
            <ALink onClick={() => onFocusTarget(h.id)}>{h.text}</ALink>
          </Fragment>
        ))}
      </span>
    ) : null;

  const dupNode =
    dupIdx.length > 0 && dupPin ? (
      <span>
        <span className="need">{t('bench.wizard.dup')}</span>{' '}
        {dupIdx.map((i, n) => (
          <Fragment key={i}>
            {n > 0 && ' и '}
            <span style={{ color: candColor(i) }}>{candGlyph(i)}</span>
          </Fragment>
        ))}{' '}
        — <code>{dupPin}</code> · <ALink onClick={() => onFocusTarget('pins')}>{t('bench.wizard.fix')}</ALink>
      </span>
    ) : null;

  const verdictNode = confirming ? (
    <span className="wiz-confirm">
      <span>
        {t('bench.wizard.confirm', {
          k: K,
          m: M,
          runs,
          word: t('bench.plural.runs', { count: runs }),
          gates: t(`bench.gates.${gatesI18nKey(gates)}`),
          judge: judgeFlow,
        })}
      </span>
      <button className="btn sm primary" disabled={submitting} onClick={onSubmit}>
        {t('bench.wizard.confirmLaunch')}
      </button>
      <button className="btn sm" onClick={cancelConfirm}>
        {t('bench.wizard.confirmCancel')}
      </button>
    </span>
  ) : holesNode || dupNode ? (
    <>
      {holesNode}
      {holesNode && dupNode && ' · '}
      {dupNode}
    </>
  ) : (
    <span className="ready-v">{t('bench.wizard.ready')}</span>
  );

  return (
    <div className="hero">
      <div className="hero-cap">
        {t('bench.wizard.heroCap')}
        <button className="hero-x" title={t('bench.wizard.heroXHint')} onClick={onCancel}>
          ✕
        </button>
      </div>
      <div className="hero-row">
        <div>
          {ready ? (
            <span
              className="go-ic"
              role="button"
              tabIndex={0}
              aria-label={t('bench.wizard.readyHint')}
              title={t('bench.wizard.readyHint')}
              onClick={askConfirm}
              onKeyDown={(event) => {
                if (event.key === 'Enter' || event.key === ' ') {
                  event.preventDefault();
                  askConfirm();
                }
              }}
            >
              ▶
            </span>
          ) : (
            <span className="draft-ic" title={t('bench.wizard.draftHint')}>
              ◌
            </span>
          )}
        </div>
        <div>
          <input
            id="wiz-name"
            className={`name-ipt${nameTouched && !name.trim() ? ' bad' : ''}`}
            value={name}
            placeholder={t('bench.wizard.namePlaceholder')}
            onChange={(e) => changeName(e.target.value)}
          />
          <div className="wiz-name-hint">
            <span title={t('bench.wizard.gridHint')}>
              {K} × {M} = <b>{runs}</b> {t('bench.plural.runs', { count: runs })}
            </span>{' '}
            · {login} · {now}
          </div>
        </div>
        <div>
          <div className="workbar">
            {variants.map((_v, i) => {
              const g = candGlyph(i);
              const c = candColor(i);
              if (!M) {
                return (
                  <div className="seg prop" key={i} title={t('bench.wizard.sqNoTasksHint', { glyph: g })}>
                    <div className="pf-edge" style={{ background: '#b9c0c9' }} />
                    <div className="pf-track dash" />
                  </div>
                );
              }
              if (merged) {
                return (
                  <div className="seg prop" key={i} title={t('bench.wizard.sqMergedHint', { m: M, k: K })}>
                    <div className="pf" style={{ width: '100%', background: `${c}4d` }} />
                  </div>
                );
              }
              return (
                <div className="seg" key={i}>
                  {taskIds.map((id) => {
                    const task = taskMap.get(id);
                    return (
                      <div
                        key={id}
                        className="sq hsq"
                        data-sq={id}
                        style={{ background: `${c}4d` }}
                        title={t('bench.wizard.sqTaskHint', {
                          id: task?.taskKey ?? id,
                          title: task?.title ?? id,
                        })}
                      />
                    );
                  })}
                </div>
              );
            })}
          </div>
          <div className="worknums" title={t('bench.wizard.counterHint')}>
            {runs} {t('bench.plural.cells', { count: runs })} · {runs}{' '}
            {t('bench.plural.runs', { count: runs })}
          </div>
          <div className="recipes">
            {variants.map((v, i) => {
              const dup = dupIdx.includes(i);
              return (
                <div className={`rslot${dup ? ' dup' : ''}`} key={i}>
                  <div className="r1">
                    <span
                      className="gly"
                      style={{ color: candColor(i), fontSize: 15 }}
                      title={t('bench.wizard.slotKeyHint', { key: autoKey(v.label.trim(), i) })}
                    >
                      {candGlyph(i)}
                    </span>
                    <input
                      className="r-lab"
                      value={v.label}
                      placeholder={t('bench.wizard.slotLabelPlaceholder')}
                      onChange={(e) => setVariantLabel(i, e.target.value)}
                    />
                    <button
                      className="r-x"
                      disabled={K <= 2}
                      title={K <= 2 ? t('bench.wizard.slotRemoveGuard') : t('bench.wizard.slotRemove')}
                      onClick={() => removeVariant(i)}
                    >
                      ✕
                    </button>
                  </div>
                  <div className="r2">
                    <select
                      className="r-sel"
                      title={t('bench.wizard.slotFlowHint')}
                      value={v.flow}
                      onChange={(e) => setVariantFlow(i, e.target.value)}
                    >
                      {flowOptions.map((pin) => (
                        <option key={pin} value={pin}>
                          {pin}
                        </option>
                      ))}
                    </select>
                    <select
                      className="r-sel"
                      title={t('bench.wizard.slotModelHint')}
                      value={v.model ?? ''}
                      onChange={(e) => setVariantModel(i, e.target.value || null)}
                    >
                      <option value="">—</option>
                      {modelOptions.map((m) => (
                        <option key={m} value={m}>
                          {m}
                        </option>
                      ))}
                    </select>
                  </div>
                </div>
              );
            })}
            <div className="rslot ghost">
              <button
                className="btn link"
                disabled={K >= MAX_VARIANTS}
                title={K >= MAX_VARIANTS ? t('bench.wizard.addCandidateGuard') : t('bench.wizard.addCandidateHint')}
                onClick={addVariant}
              >
                {t('bench.wizard.addCandidate')}
              </button>
            </div>
          </div>
          <div className="verdict">{verdictNode}</div>
        </div>
      </div>
      <div className="hero-cond">
        <span className="cond">
          {t('bench.wizard.condGates')}{' '}
          <span className="segc">
            {(['auto_approve', 'manual'] as GatesMode[]).map((value) => (
              <button
                key={value}
                className={gates === value ? 'on' : ''}
                title={t(`bench.gates.${gatesI18nKey(value)}Hint`)}
                onClick={() => setGates(value)}
              >
                {t(`bench.gates.${gatesI18nKey(value)}`)}
              </button>
            ))}
          </span>
        </span>
        <span className="cond">
          {t('bench.wizard.condJudge')}{' '}
          <select
            id="wiz-judge"
            className="cond-sel"
            title={t('bench.wizard.condJudgeHint')}
            value={judgeFlow}
            onChange={(e) => setJudgeFlow(e.target.value)}
          >
            {judgeOptions.map((pin) => (
              <option key={pin} value={pin}>
                {pin}
              </option>
            ))}
          </select>
        </span>
        <span className={`cond${projectId ? '' : ' off'}`}>
          {t('bench.wizard.condProject')}{' '}
          <select
            id="wiz-project"
            className="cond-sel"
            title={t('bench.wizard.condProjectHint')}
            value={projectId}
            onChange={(e) => changeProject(e.target.value)}
          >
            <option value="">—</option>
            {projects.map((p) => (
              <option key={p.id} value={p.id}>
                {p.name}
              </option>
            ))}
          </select>
        </span>
      </div>
    </div>
  );
}
