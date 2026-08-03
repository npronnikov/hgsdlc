/**
 * IdeaStage — state-less блок заголовка ("What are we inventing today?").
 * Порт дословный render-блока `.vp-entry-headline` из pages/ProductPipelineMvp.jsx.
 */

import { Typography } from 'antd';

const { Title, Text } = Typography;

interface IdeaStageProps {
  isHeadlineHidden: boolean;
  keepHeadlineSpaceOnStop: boolean;
  shouldRender: boolean;
}

export function IdeaStage({
  isHeadlineHidden,
  keepHeadlineSpaceOnStop,
  shouldRender,
}: IdeaStageProps): JSX.Element | null {
  if (!shouldRender) {
    return null;
  }
  return (
    <div
      className={`vp-entry-headline ${isHeadlineHidden ? 'is-hidden' : ''} ${keepHeadlineSpaceOnStop ? 'is-return-prepared' : ''}`}
    >
      <Title level={2} className="vp-entry-title">
        What are we inventing today?
      </Title>
      <Text className="vp-entry-subtitle">
        Describe the business request and the system will drive it to a dev-ready result.
      </Text>
    </div>
  );
}
