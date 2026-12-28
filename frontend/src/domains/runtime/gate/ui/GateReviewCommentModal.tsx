import { TESTIDS } from '@shared/testids';
import { commentTargetLabel } from '../model/commentTypes';
import { usePermissionVisibility } from '@shared/rbac/PermissionVisibility';
import { useState } from 'react';
import { styleProperties, type VisualChange, type VisualProposal, type StyleProperty, type VisualReviewTarget } from '@domains/runtime/code';
import { BgColorsOutlined, BorderInnerOutlined, BorderOuterOutlined, CloseOutlined, ColumnWidthOutlined,
  FontColorsOutlined, FontSizeOutlined, UndoOutlined } from '@ant-design/icons';
import { Alert, Button, Input, Select, Slider, Modal, Space, Tooltip, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UseGateReviewCommentsResult } from '../hooks/useGateReviewComments';
export interface GateReviewCommentModalProps {
  comments: UseGateReviewCommentsResult;
  getContainer?: HTMLElement;
}
export function GateReviewCommentModal({ comments, getContainer }: GateReviewCommentModalProps) {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const { draft } = comments;
  const valid = !!draft?.body.trim();
  return <Modal open={visible && !!draft && !comments.rebinding} styles={{ wrapper: { display: visible ? undefined : 'none' }, mask: { display: visible ? undefined : 'none' } }} title={t('gate.review.comments.add')} getContainer={getContainer}
    onCancel={comments.close} closable={!comments.submitting && !comments.refreshing && !comments.canRetry} maskClosable={false}
    footer={<Space>
      <ReviewActions comments={comments} />
      <Button type="primary" data-testid={TESTIDS.gate.commentSave} disabled={!comments.canCreate || !valid} loading={comments.submitting}
        onClick={() => { if (visible) void comments.save(); }}>{t('gate.review.comments.save')}</Button>
    </Space>}>
    {draft && <>
      {draft.context.contextType === 'VISUAL' ? <>
        <Space size={6} wrap style={{ marginBottom: 8 }}>
          {draft.context.visualContext.element_id || draft.context.visualContext.element_path ? <>
            <Typography.Text strong>{t('designReview.element')}</Typography.Text>
            {draft.context.elementTag && <Typography.Text code>{`<${draft.context.elementTag}>`}</Typography.Text>}
            <Typography.Text code>{draft.context.visualContext.element_id ?? draft.context.visualContext.element_path}</Typography.Text>
          </> : <Typography.Text strong>{t('designReview.entireImage')}</Typography.Text>}
        </Space>
        {draft.context.visualContext.quote && <div className="gate-discussion-code gate-review-comment-code" style={{ fontFamily: 'inherit', marginTop: 0 }}>{draft.context.visualContext.quote}</div>}
      </> : <>
        <Typography.Text code>{commentTargetLabel(draft.context)} · {`${draft.context.range.startLineNumber}:${draft.context.range.startColumn}–${draft.context.range.endLineNumber}:${draft.context.range.endColumn}`}</Typography.Text>
        <pre className="gate-discussion-code gate-review-comment-code"><code>{draft.context.selectedText}</code></pre>
      </>}
      <ReviewErrors comments={comments} />
      <Input.TextArea data-testid={TESTIDS.gate.commentBody} className="instruction-textarea" aria-label={t('gate.review.comments.body')}
        placeholder={t('gate.review.comments.body')} value={draft.body}
        onChange={(event) => comments.setBody(event.target.value)} rows={5} disabled={comments.submitting} />
    </>}
  </Modal>;
}

function ReviewErrors({ comments }: GateReviewCommentModalProps) {
  const { t } = useTranslation();
  return <>
      {comments.error && <Alert type="error" showIcon message={t('gate.review.comments.saveFailed')} description={comments.error.message} />}
      {comments.sourceConflict && <Alert type="warning" message={t('gate.review.comments.sourceConflict')} />}
      {comments.refreshFailed && <Alert type="error" showIcon message={t('gate.review.loadFailed')} />}
      {comments.conflict && <Typography.Paragraph>{t('gate.review.conflict')}</Typography.Paragraph>}
  </>;
}

function ReviewActions({ comments }: GateReviewCommentModalProps) {
  const { t } = useTranslation();
  return <>
      <Button onClick={comments.close} disabled={comments.submitting || comments.refreshing || comments.canRetry}>{t('common.cancel')}</Button>
      {(comments.conflict || comments.refreshFailed || comments.refreshing) && <Button onClick={() => void comments.refreshReview()} loading={comments.refreshing}
        disabled={comments.submitting}>{t('gate.review.refresh')}</Button>}
      {comments.sourceConflict && <Button loading={comments.refreshing} onClick={() => void comments.rebindSource()}>{t('gate.review.comments.rebindSource')}</Button>}
      {comments.canRetry && <Button onClick={() => void comments.retry()} loading={comments.submitting} disabled={comments.refreshing}>{t('gate.review.retry')}</Button>}
  </>;
}

type Field = 'text' | StyleProperty;
const propertyIcons = {
  text: FontSizeOutlined, color: FontColorsOutlined, 'background-color': BgColorsOutlined,
  padding: BorderInnerOutlined, margin: BorderOuterOutlined, gap: ColumnWidthOutlined,
};
function proposedChange(field: Field, value: string, target: VisualReviewTarget): VisualChange | undefined {
  if (field === 'text') {
    const quote = target.visualContext.quote;
    if (!quote || !target.simpleText || !value.trim() || value === quote || /[\p{Cc}]/u.test(value)) return;
    return { type: 'replace_text', old: quote, new: value };
  }
  const tokens = target.styleTokens?.[field];
  if (tokens?.length) {
    if (!tokens.includes(value)) return;
    return { type: 'set_style_token', property: field, old: null, new: value };
  }
  const color = field === 'color' || field === 'background-color';
  if (!color && /^(0|[1-9]\d{0,2})$/.test(value)) value += 'px';
  if (!(color ? /^#[0-9a-f]{6}$/i : /^(0|[1-9]\d{0,2})px$/).test(value)) return;
  return { type: 'set_style_value', property: field, old: null, new: value };
}

type Values = Partial<Record<Field, string>>;
function proposal(values: Values, target: VisualReviewTarget): VisualProposal | undefined {
  const changes = (Object.keys(values) as Field[]).flatMap(field => {
    const change = proposedChange(field, values[field]!, target);
    return change ? [change] : [];
  });
  return changes.length > 1 ? { type: 'batch', changes } : changes[0];
}

export function GateVisualEditor({ comments, target }: GateReviewCommentModalProps & { target: VisualReviewTarget }) {
  const { t } = useTranslation();
  const visible = usePermissionVisibility();
  const [selection, setSelection] = useState<{ target: VisualReviewTarget; field: Field; values: Values }>();
  const active = selection?.target === target ? selection : undefined;
  const text = target.simpleText && target.visualContext.quote;
  const field = active?.field ?? (text ? 'text' : 'color');
  const tokens = field === 'text' ? [] : target.styleTokens?.[field] ?? [];
  const values = active?.values ?? {};
  const value = values[field] ?? (field === 'text' ? text || '' : '');
  const color = field === 'color' || field === 'background-color';
  const disabled = comments.submitting || comments.canRetry || comments.refreshing;
  const change = proposedChange(field, value, target);
  const update = (property: Field, next: string) => {
    const updated = { ...values, [property]: next };
    setSelection({ target, field: property, values: updated });
    comments.setPreview(proposal(updated, target));
  };
  if (!visible) return null;
  const fields: Field[] = text ? ['text', ...styleProperties] : [...styleProperties];
  const initial = field === 'text' ? text || '' : '';
  const pending = proposal(values, target);
  const invalid = fields.some(key => {
    const next = values[key];
    return !!next && !(key === 'text' && next === text) && !proposedChange(key, next, target);
  });
  const save = () => {
    if (pending && !invalid && comments.canCreate && !disabled) void comments.save(pending);
  };
  return <section className="visual-inspector" onKeyDown={event => {
    if (event.key === 'Enter' && (event.metaKey || event.ctrlKey)) { event.preventDefault(); save(); }
  }}>
    <header>
      <Typography.Text code>{target.elementTag ?? 'HTML'}</Typography.Text>
      <Typography.Text strong ellipsis style={{ flex: 1, minWidth: 0 }}>
        {target.visualContext.element_id || target.visualContext.quote || target.visualContext.element_path}
      </Typography.Text>
      <Button type="text" size="small" icon={<UndoOutlined />} aria-label={t('designReview.resetValue')}
        title={t('designReview.resetValue')} disabled={disabled || initial === value} onClick={() => update(field, initial)} />
      <Button type="text" size="small" icon={<CloseOutlined />} aria-label={t('common.close')}
        title={t('common.cancel') + ' (Esc)'} disabled={disabled} onClick={comments.close} />
    </header>
    <div role="group" aria-label={t('designReview.action')} className="visual-inspector-tools">
      {fields.map(key => {
        const Icon = propertyIcons[key];
        const label = t('designReview.fields.' + key);
        return <Tooltip title={label} key={key} placement="top">
          <button type="button" disabled={disabled} aria-label={label} aria-pressed={field === key}
            data-modified={!!proposedChange(key, values[key] ?? '', target)}
            onClick={() => { if (key !== field) setSelection({ target, field: key, values }); }}>
            <Icon />
          </button>
        </Tooltip>;
      })}
    </div>
    <div className="visual-inspector-label">
      <strong>{t('designReview.fields.' + field)}</strong>
      <span>{field === 'text' ? value.length + '/512' : tokens.length ? 'CSS' : color ? 'HEX' : 'px'}</span>
    </div>
    {field === 'text'
      ? <Input aria-label={t('designReview.newValue')} disabled={disabled} maxLength={512} value={value}
        onFocus={event => event.target.select()} onChange={event => update(field, event.target.value)} />
      : tokens.length
        ? <Select aria-label={t('designReview.newValue')} style={{ width: '100%' }} disabled={disabled}
          placeholder={t('designReview.newValue')} value={value || undefined}
          options={tokens.map(token => ({ value: token, label: token }))} onChange={next => update(field, next)} />
        : color
          ? <>
            <Input aria-label={t('designReview.newValue')} disabled={disabled} value={value}
              placeholder="#3366ff" maxLength={7}
              prefix={<input type="color" aria-label={t('designReview.pickColor')} disabled={disabled}
                value={change ? value : '#000000'} onChange={event => update(field, event.target.value)} />}
              status={value && !change ? 'error' : undefined} onChange={event => update(field, event.target.value)} />
            <div className="visual-inspector-options visual-inspector-palette">
              {['#ffffff', '#111827', '#64748b', '#2563eb', '#7c3aed', '#db2777', '#dc2626', '#ea580c', '#059669'].map(hex =>
                <button type="button" key={hex} title={hex} aria-label={hex} aria-pressed={value.toLowerCase() === hex}
                  disabled={disabled} style={{ backgroundColor: hex }} onClick={() => update(field, hex)} />)}
            </div>
          </>
          : <>
            <div className="visual-inspector-spacing">
              <Slider aria-label={t('designReview.fields.' + field)} min={0} max={Math.max(64, change ? parseInt(value, 10) : 0)}
                disabled={disabled} value={change ? parseInt(value, 10) : 0} onChange={px => update(field, px + 'px')} />
              <Input aria-label={t('designReview.newValue')} disabled={disabled} value={value}
                placeholder="16px" maxLength={5} status={value && !change ? 'error' : undefined}
                onChange={event => update(field, event.target.value)} />
            </div>
            <div className="visual-inspector-options">
              {[0, 4, 8, 12, 16, 24, 32, 48].map(px => <button type="button" key={px} disabled={disabled}
                aria-pressed={value === px + 'px'} onClick={() => update(field, px + 'px')}>{px}</button>)}
            </div>
          </>}
    {value && !change && value !== initial && <Typography.Text type="danger" role="alert">
      {t(field === 'text' ? 'designReview.invalidText' : color ? 'designReview.noColorToken' : 'designReview.noSpacingToken')}
    </Typography.Text>}
    <ReviewErrors comments={comments} />
    <footer>
      <ReviewActions comments={comments} />
      <Button type="primary" data-testid={TESTIDS.gate.commentSave} disabled={!comments.canCreate || !pending || invalid}
        loading={comments.submitting} onClick={save}>{t('designReview.saveChange')}{pending?.type === 'batch' && ' (' + pending.changes.length + ')'}</Button>
    </footer>
    <small>{t('designReview.requestHint')}</small>
  </section>;
}
