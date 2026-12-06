import { Button, Checkbox, Input, Radio, Space, Tag } from 'antd';
import { QuestionCircleOutlined } from '@ant-design/icons';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { buildQuestionAnswers, type PendingQuestion } from '../model';

export interface RepoChatQuestionCardProps {
  question: PendingQuestion;
  onAnswer: (questionId: string, answers: Record<string, string> | null) => Promise<boolean>;
}

/** Вопрос агента: варианты (один или несколько), свой ответ и «Пропустить». */
export function RepoChatQuestionCard({ question, onAnswer }: RepoChatQuestionCardProps): JSX.Element {
  const { t } = useTranslation();
  const [selected, setSelected] = useState<Record<number, string[]>>({});
  const [custom, setCustom] = useState<Record<number, string>>({});
  const [submitting, setSubmitting] = useState(false);
  const answers = buildQuestionAnswers(question.questions, selected, custom);
  // можно ответить не на все вопросы: неотвеченные агент получит как «без ответа»
  const hasAnswer = Object.keys(answers).length > 0;

  const submit = async (value: Record<string, string> | null): Promise<void> => {
    setSubmitting(true);
    try {
      await onAnswer(question.id, value);
    } finally {
      setSubmitting(false);
    }
  };

  return (
    <section className="repo-chat-question" aria-label={t('repoChat.question.title')}>
      <header className="repo-chat-question-title">
        <QuestionCircleOutlined aria-hidden /> {t('repoChat.question.title')}
      </header>
      {question.questions.map((item, index) => (
        <fieldset key={index} className="repo-chat-question-item">
          <legend>
            {item.header && <Tag>{item.header}</Tag>}
            <span className="repo-chat-question-text">{item.question}</span>
          </legend>
          {item.multi_select ? (
            <Checkbox.Group
              value={selected[index] ?? []}
              onChange={(values) => setSelected((prev) => ({ ...prev, [index]: values as string[] }))}
            >
              <Space direction="vertical" size={4}>
                {item.options.map((option) => (
                  <Checkbox key={option.label} value={option.label}>
                    <span className="repo-chat-question-option">{option.label}</span>
                    {option.description && <span className="repo-chat-question-hint">{option.description}</span>}
                  </Checkbox>
                ))}
              </Space>
            </Checkbox.Group>
          ) : (
            <Radio.Group
              value={(selected[index] ?? [])[0]}
              onChange={(event) => setSelected((prev) => ({ ...prev, [index]: [event.target.value as string] }))}
            >
              <Space direction="vertical" size={4}>
                {item.options.map((option) => (
                  <Radio key={option.label} value={option.label}>
                    <span className="repo-chat-question-option">{option.label}</span>
                    {option.description && <span className="repo-chat-question-hint">{option.description}</span>}
                  </Radio>
                ))}
              </Space>
            </Radio.Group>
          )}
          <Input
            size="small"
            className="repo-chat-question-custom"
            aria-label={t('repoChat.question.customFor', { index: index + 1 })}
            placeholder={t('repoChat.question.custom')}
            value={custom[index] ?? ''}
            onChange={(event) => setCustom((prev) => ({ ...prev, [index]: event.target.value }))}
          />
        </fieldset>
      ))}
      <div className="repo-chat-question-actions">
        <Button type="primary" disabled={!hasAnswer} loading={submitting} onClick={() => void submit(answers)}>
          {t('repoChat.question.submit')}
        </Button>
        <Button disabled={submitting} onClick={() => void submit(null)}>
          {t('repoChat.question.skip')}
        </Button>
      </div>
    </section>
  );
}
