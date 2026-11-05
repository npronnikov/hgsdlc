/**
 * Мастер запуска эксперимента (01-mockup-spec §9): кнопки — в панели хедера
 * («▶ Запустить · N»), hero-скелет, каталог задач, легенда. Cmd/Ctrl+Enter —
 * запуск (§10.2); слова-ссылки «не хватает: …» — фокус с flash-анимацией (§10.4).
 */

import { useCallback, useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { Button } from 'antd';
import { HeaderActionsPortal } from '@app/shell';
import { message, ErrorSummary } from '@shared/index';
import { useWizard, type WizardHoleId } from '../../hooks/useWizard';
import { WizardHero } from './WizardHero';
import { TaskCatalog } from './TaskCatalog';
import '../bench.css';

function flash(el: Element): void {
  el.scrollIntoView({ block: 'center' });
  el.classList.remove('flash');
  void (el as HTMLElement).offsetWidth;
  el.classList.add('flash');
}

export function WizardPage(): JSX.Element {
  const { t } = useTranslation();
  const vm = useWizard();
  const navigate = useNavigate();
  const rootRef = useRef<HTMLDivElement>(null);

  const doSubmit = useCallback(async () => {
    const id = await vm.submit();
    if (id) {
      message.success(t('bench.wizard.createdToast'));
      navigate(`/benchmark/${id}`);
    }
  }, [vm, navigate, t]);

  const focusTarget = useCallback((id: WizardHoleId | 'pins') => {
    if (id === 'name' || id === 'project' || id === 'judge') {
      const el = document.getElementById(
        id === 'name' ? 'wiz-name' : id === 'judge' ? 'wiz-judge' : 'wiz-project',
      ) as HTMLInputElement | HTMLSelectElement | null;
      if (el) {
        el.focus();
        el.scrollIntoView({ block: 'center' });
      }
      return;
    }
    if (id === 'label') {
      const inputs = Array.from(
        rootRef.current?.querySelectorAll<HTMLInputElement>('.rslot input.r-lab') ?? [],
      );
      const empty = inputs.find((i) => !i.value);
      if (empty) {
        const slot = empty.closest('.rslot');
        if (slot) flash(slot);
        empty.focus();
        empty.scrollIntoView({ block: 'center' });
      }
      return;
    }
    if (id === 'tasks') {
      const el = document.getElementById('wiz-tasks');
      if (el) flash(el);
      return;
    }
    if (id === 'model') {
      // пустая модель — селект показывает плейсхолдер-опцию «—»
      rootRef.current?.querySelectorAll('.rslot .r2 .ant-select').forEach((sel) => {
        const slot = sel.closest('.rslot');
        const item = sel.querySelector('.ant-select-selection-item');
        if (slot && (!item || item.textContent === '—')) flash(slot);
      });
      return;
    }
    rootRef.current?.querySelectorAll('.rslot.dup').forEach(flash);
  }, []);

  // Cmd/Ctrl+Enter — запуск без подтверждения.
  const submitRef = useRef(doSubmit);
  submitRef.current = doSubmit;
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent): void => {
      if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
        e.preventDefault();
        void submitRef.current();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, []);

  return (
    <div className="bench-wizard" ref={rootRef}>
      <HeaderActionsPortal>
        <div className="page-header page-header-controls bench-header-controls">
          <Button onClick={() => navigate('/benchmark')}>{t('bench.wizard.cancel')}</Button>
          <Button
            type="primary"
            id="wiz-go"
            disabled={!vm.ready}
            loading={vm.submitting}
            title={vm.ready ? t('bench.wizard.launchReadyHint') : vm.needText}
            onClick={() => void doSubmit()}
          >
            {t('bench.wizard.launch')}
          </Button>
        </div>
      </HeaderActionsPortal>
      <div className="wiz-cols">
        {vm.saveFeedback.summaryError ? (
          <div style={{ width: '100%', marginBottom: 12 }}>
            <ErrorSummary error={vm.saveFeedback.summaryError} fallback={t('bench.wizard.createFailed')} />
          </div>
        ) : null}
        <WizardHero vm={vm} onFocusTarget={focusTarget} />
        <TaskCatalog vm={vm} />
      </div>
    </div>
  );
}
