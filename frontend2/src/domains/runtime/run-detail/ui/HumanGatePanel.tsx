/**
 * HumanGatePanel — порт frontend/src/components/run/HumanGatePanel.jsx (2 строки).
 * 1:1 перенос.
 *
 * В v1 это был тонкий re-export gate/GatePanel.jsx. В frontend2 точка входа гейта
 * переехала в домен runtime/gate (GatePanel), поэтому здесь аналогичный re-export.
 *
 * Контракт GatePanel идентичен v1: runId, gateId, onResolved, compact.
 */

import { GatePanel, type GatePanelProps } from '@domains/runtime/gate';

export type HumanGatePanelProps = GatePanelProps;

export function HumanGatePanel(props: HumanGatePanelProps): JSX.Element {
  return <GatePanel {...props} />;
}

export default HumanGatePanel;
