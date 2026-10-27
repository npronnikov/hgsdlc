import { useMemo, useRef, useState } from 'react';
import { MonacoEditor as Editor } from '@shared/ui/MonacoEditor';
import { Segmented, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import {
  configureMonacoThemes,
  getMonacoThemeName,
  HumanFormViewer,
  isHumanForm,
  useThemeMode,
} from '@shared/index';

const { Text } = Typography;

interface FormArtifactEditorProps {
  content?: string;
  onChange?: (nextString: string) => void;
  readOnly?: boolean;
}

/**
 * Редактор артефакта-опросника (human-form) с тумблером Форма ↔ JSON.
 * Хранит ОДИН строковый буфер (JSON-текст артефакта) снаружи — компонент контролируемый,
 * оба режима отображения пишут в этот же буфер через onChange(nextString).
 */
export default function FormArtifactEditor({
  content,
  onChange,
  readOnly = false,
}: FormArtifactEditorProps): JSX.Element {
  const { t } = useTranslation();
  const [tab, setTab] = useState<'form' | 'json'>('form');
  const [jsonError, setJsonError] = useState('');
  const { isDark } = useThemeMode();
  const monacoTheme = getMonacoThemeName(isDark);

  const formJson = useMemo(() => isHumanForm(content), [content]);

  // Отслеживаем последний текст, введённый в JSON-редактор, отдельно от пропа `content`:
  // проп обновляется через onChange только когда родитель прокидывает новое значение обратно,
  // а валидация на blur должна смотреть на то, что реально сейчас в редакторе.
  const jsonBufferRef = useRef(content ?? '');
  jsonBufferRef.current = content ?? '';

  const handleFormChange = (nextString: string) => {
    setJsonError('');
    onChange?.(nextString);
  };

  const handleJsonChange = (nextString: string | undefined) => {
    jsonBufferRef.current = nextString ?? '';
    onChange?.(nextString ?? '');
  };

  const handleJsonBlur = () => {
    try {
      const parsed = JSON.parse(jsonBufferRef.current) as { kind?: string };
      if (!parsed || parsed.kind !== 'human-form') {
        setJsonError(t('code.jsonKindRequired'));
        return;
      }
      setJsonError('');
    } catch (err) {
      setJsonError(t('code.invalidJson', { message: (err as Error).message }));
    }
  };

  const handleJsonBlurRef = useRef(handleJsonBlur);
  handleJsonBlurRef.current = handleJsonBlur;

  const handleTabChange = (nextTab: 'form' | 'json') => {
    if (nextTab === 'form' && jsonError) {
      // Блокируем переключение на Форма, пока JSON невалиден.
      return;
    }
    setTab(nextTab);
  };

  return (
    <div style={{ height: '100%', display: 'flex', flexDirection: 'column', minHeight: 0 }}>
      <div
        style={{
          padding: '6px 10px',
          borderBottom: '1px solid var(--border)',
          display: 'flex',
          alignItems: 'center',
          gap: 12,
        }}
      >
        <Segmented
          size="small"
          value={tab}
          onChange={handleTabChange}
          options={[
            { label: t('code.formTab'), value: 'form' },
            { label: 'JSON', value: 'json' },
          ]}
        />
        {jsonError && <Text type="danger" style={{ fontSize: 12 }}>{jsonError}</Text>}
      </div>
      <div style={{ flex: 1, minHeight: 0, overflow: 'auto' }}>
        {tab === 'form' ? (
          formJson ? (
            <div style={{ padding: '8px 16px' }}>
              <HumanFormViewer formJson={formJson} onChange={handleFormChange} readOnly={readOnly} />
            </div>
          ) : (
            <div style={{ padding: 16 }}>
              <Text type="warning">{t('code.notHumanForm')}</Text>
            </div>
          )
        ) : (
          <Editor
            height="100%"
            beforeMount={configureMonacoThemes}
            onMount={(editor) => {
              editor.onDidBlurEditorText(() => handleJsonBlurRef.current());
            }}
            theme={monacoTheme}
            language="json"
            value={content ?? ''}
            onChange={handleJsonChange}
            options={{ readOnly, minimap: { enabled: false }, fontSize: 13, scrollBeyondLastLine: false }}
          />
        )}
      </div>
    </div>
  );
}
