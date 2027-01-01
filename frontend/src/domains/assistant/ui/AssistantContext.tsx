import { Alert, Button, Spin } from 'antd';
import { useTranslation } from 'react-i18next';
import { TESTIDS } from '@shared/index';
import type { UseAssistantChat } from '../hooks';
import type { ContextItem } from '../model';
import { useAssistantContext } from '../hooks/useAssistantContext';
import type { AssistantPage } from '../hooks/useAssistantPage';

function RequestDetails({ model, details }: Pick<ContextItem, 'model' | 'details'>) {
  const { t, i18n } = useTranslation();
  const { files = [], tools = [], inputTokens, outputTokens } = details ?? {};
  if (!model && inputTokens == null && outputTokens == null && !files.length && !tools.length) return null;

  return (
    <dl className="assistant-request-details">
      {model && <div>
        <dt>{t('assistant.contextModel')}</dt>
        <dd data-testid={TESTIDS.assistant.contextModel}>{model}</dd>
      </div>}
      {inputTokens != null && <div>
        <dt>{t('assistant.inputTokens')}</dt>
        <dd data-testid={TESTIDS.assistant.contextInputTokens}>{inputTokens.toLocaleString(i18n.language)}</dd>
      </div>}
      {outputTokens != null && <div>
        <dt>{t('assistant.outputTokens')}</dt>
        <dd data-testid={TESTIDS.assistant.contextOutputTokens}>{outputTokens.toLocaleString(i18n.language)}</dd>
      </div>}
      {files.length > 0 && <div>
        <dt>{t('assistant.contextFiles')}</dt>
        <dd><ul data-testid={TESTIDS.assistant.contextFiles}>
          {files.map((file, index) => <li key={index}>{file}</li>)}
        </ul></dd>
      </div>}
      {tools.length > 0 && <div>
        <dt>{t('assistant.contextTools')}</dt>
        <dd><ul data-testid={TESTIDS.assistant.contextTools}>
          {tools.map((tool, index) => <li key={index}>{tool}</li>)}
        </ul></dd>
      </div>}
    </dl>
  );
}

export function AssistantContext({ page, chat }: { page: AssistantPage; chat: UseAssistantChat }) {
  const { t, i18n } = useTranslation();
  const { result, retry } = useAssistantContext(page, chat.id, chat.draft, chat.model,
    chat.readOnly, chat.selectedDiff, chat.isTyping);

  return (
    <section className="assistant-snapshots" aria-label={t('assistant.context')}
      data-testid={TESTIDS.assistant.contextPanel}>
      {!result ? <Spin /> : 'error' in result ? (
        <Alert type="error" message={t('assistant.contextFailed')}
          action={<Button onClick={retry}>{t('common.retry')}</Button>} />
      ) : result.preview !== undefined ? (
        <>
          <h3>{t('assistant.preview')}</h3>
          <p>{t('assistant.previewHelp')}</p>
          <pre data-testid={TESTIDS.assistant.contextPreview}>{result.preview}</pre>
        </>
      ) : result.items.length === 0 ? (
        <p>{t('assistant.noSnapshots')}</p>
      ) : (
        <>
          <p>{t('assistant.contextHelp')}</p>
          {result.items.slice().reverse().map(({ prompt, answer, created_at, status, model, details }, index) => (
            <details key={created_at + index} open={index === 0}>
              <summary>
                {t('assistant.request', { number: result.items.length - index })}
                <time dateTime={created_at}>{new Date(created_at).toLocaleString(i18n.language)}</time>
              </summary>
              <p>{t('assistant.requestStatus', { status: t(`assistant.status.${status.toLowerCase()}`, status) })}</p>
              <RequestDetails model={model} details={details} />
              <pre data-testid={TESTIDS.assistant.contextPrompt}>{prompt}</pre>
              {answer != null && <>
                <h4>{t('assistant.answer')}</h4>
                <pre data-testid={TESTIDS.assistant.contextAnswer}>{answer}</pre>
              </>}
            </details>
          ))}
        </>
      )}
    </section>
  );
}
