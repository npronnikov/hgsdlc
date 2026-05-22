/**
 * Мастер запуска эксперимента (01-mockup-spec §9): кнопки — в панели хедера
 * («▶ Запустить · N»), hero-скелет, каталог задач, легенда. Cmd/Ctrl+Enter —
 * подтвердить/запустить (§10.2); слова-ссылки «не хватает: …» — фокус с
 * flash-анимацией (§10.4).
 */

import { useCallback, useEffect, useRef } from 'react';
import { useTranslation } from 'react-i18next';
import { useNavigate } from 'react-router-dom';
import { Button } from 'antd';
import { HeaderActionsPortal } from '@app/shell';
import { useAuth, message } from '@shared/index';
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
  const { user } = useAuth();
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
      rootRef.current?.querySelectorAll<HTMLSelectElement>('.rslot select.r-sel').forEach((sel) => {
        const slot = sel.closest('.rslot');
        if (!sel.value && slot) flash(slot);
      });
      return;
    }
    rootRef.current?.querySelectorAll('.rslot.dup').forEach(flash);
  }, []);

  // Cmd/Ctrl+Enter: открытый confirm — сабмит, иначе — запрос подтверждения.
  const vmRef = useRef(vm);
  vmRef.current = vm;
  const submitRef = useRef(doSubmit);
  submitRef.current = doSubmit;
  useEffect(() => {
    const onKeyDown = (e: KeyboardEvent): void => {
      if ((e.metaKey || e.ctrlKey) && e.key === 'Enter') {
        e.preventDefault();
        const current = vmRef.current;
        if (current.confirming) void submitRef.current();
        else current.askConfirm();
      }
    };
    window.addEventListener('keydown', onKeyDown);
    return () => window.removeEventListener('keydown', onKeyDown);
  }, []);

  const now = new Date().toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' });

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
            onClick={vm.askConfirm}
          >
            {t('bench.wizard.launch')} · {vm.runs}{' '}
            {t('bench.plural.runs', { count: vm.runs })} <span className="kbd">⌘↩</span>
          </Button>
        </div>
      </HeaderActionsPortal>
      <h1 className="page-title">{t('bench.wizard.title')}</h1>
      <WizardHero
        vm={vm}
        login={user?.username ?? ''}
        now={now}
        onCancel={() => navigate('/benchmark')}
        onSubmit={() => void doSubmit()}
        onFocusTarget={focusTarget}
      />
      <TaskCatalog vm={vm} />
      <div className="legend-note">
        <div>
          <span className="lgly">● ■ ◆ ✦ ⬢</span> — {t('bench.wizard.legendGlyphs')} · ◌ {t('bench.wizard.legendDraft')} · ▶ {t('bench.wizard.legendReady')}
        </div>
        <div>{t('bench.wizard.legendSquare')}</div>
        <div>{t('bench.wizard.legendRules')}</div>
      </div>
    </div>
  );
}
