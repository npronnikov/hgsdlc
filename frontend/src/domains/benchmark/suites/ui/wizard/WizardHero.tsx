/**
 * Карточка параметров мастера (01-mockup-spec §9.3): секция «Параметры бенчмарка»
 * в стиле страницы старта флоу (Card + bordered-секция, Form.Item + Select, по
 * полю на строку, обязательные — со звёздочкой), ниже — секция кандидатов:
 * wizBar-скелет строки реестра, слоты по одному в строку, вердикт-строка.
 */

import { Fragment } from 'react';
import { useTranslation } from 'react-i18next';
import { Card, Form, Input, Select } from 'antd';
import { candColor, candGlyph, gatesI18nKey } from '../../model/constants';
import { autoKey } from '../../model/derived';
import { type UseWizardResult, type WizardHoleId, MAX_VARIANTS } from '../../hooks/useWizard';
import type { GatesMode } from '../../model/types';
import { ALink } from '../ALink';

interface WizardHeroProps {
  vm: UseWizardResult;
  onFocusTarget: (id: WizardHoleId | 'pins') => void;
}

export function WizardHero({ vm, onFocusTarget }: WizardHeroProps) {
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
    dupCombo,
    changeName,
    setVariantLabel,
    setVariantFlow,
    setVariantModel,
    addVariant,
    removeVariant,
    setGates,
    setJudgeFlow,
    changeProject,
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
    dupIdx.length > 0 && dupCombo ? (
      <span>
        <span className="need">{t('bench.wizard.dup')}</span>{' '}
        {dupIdx.map((i, n) => (
          <Fragment key={i}>
            {n > 0 && ' и '}
            <span style={{ color: candColor(i) }}>{candGlyph(i)}</span>
          </Fragment>
        ))}{' '}
        — <code>{dupCombo}</code> · <ALink onClick={() => onFocusTarget('pins')}>{t('bench.wizard.fix')}</ALink>
      </span>
    ) : null;

  const verdictNode = holesNode || dupNode ? (
    <>
      {holesNode}
      {holesNode && dupNode && ' · '}
      {dupNode}
    </>
  ) : null;

  return (
    <Card className="wiz-card">
      <div className="wiz-section">
        <div className="wiz-section-title">{t('bench.wizard.heroCap')}</div>
        <Form layout="vertical" component={false}>
          <Form.Item label={t('bench.wizard.fieldName')} required>
            <Input
              id="wiz-name"
              value={name}
              placeholder={t('bench.wizard.namePlaceholder')}
              status={nameTouched && !name.trim() ? 'error' : undefined}
              onChange={(e) => changeName(e.target.value)}
            />
          </Form.Item>
          <Form.Item
            label={t('bench.wizard.condProject')}
            required
            tooltip={t('bench.wizard.condProjectHint')}
          >
            <Select
              id="wiz-project"
              allowClear
              placeholder="—"
              value={projectId || undefined}
              options={projects.map((p) => ({ value: p.id, label: p.name }))}
              onChange={(value) => changeProject(value ?? '')}
            />
          </Form.Item>
          <Form.Item
            label={t('bench.wizard.condGates')}
            required
            tooltip={`${t('bench.gates.autoHint')} · ${t('bench.gates.manualHint')}`}
          >
            <Select
              value={gates}
              options={(['auto_approve', 'manual'] as GatesMode[]).map((value) => ({
                value,
                label: t(`bench.gates.${gatesI18nKey(value)}`),
              }))}
              onChange={(value) => setGates(value)}
            />
          </Form.Item>
          <Form.Item
            label={t('bench.wizard.condJudge')}
            required
            tooltip={t('bench.wizard.condJudgeHint')}
          >
            <Select
              id="wiz-judge"
              value={judgeFlow}
              options={judgeOptions.map((pin) => ({ value: pin, label: pin }))}
              onChange={(value) => setJudgeFlow(value)}
            />
          </Form.Item>
        </Form>
      </div>
      <div className="wiz-section wiz-cands">
        <div className="wiz-section-title">{t('bench.wizard.candsTitle')}</div>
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
          {t('bench.wizard.worknums', { count: runs })}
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
                  <Select
                    options={flowOptions.map((pin) => ({ value: pin, label: pin }))}
                    placeholder={t('bench.wizard.slotFlowPlaceholder')}
                    value={v.flow || undefined}
                    onChange={(value) => setVariantFlow(i, value)}
                  />
                  <Select
                    options={modelOptions.map((m) => ({ value: m, label: m }))}
                    placeholder={t('bench.wizard.slotModelPlaceholder')}
                    allowClear
                    value={v.model ?? undefined}
                    onChange={(value) => setVariantModel(i, value || null)}
                  />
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
    </Card>
  );
}
