/**
 * Витрина кластера runtime/human-gate: тонкий фасад-страница над GatePanel из
 * @domains/runtime/gate. Перенос из frontend/src/pages/HumanGate.jsx (Шаг F.3c).
 * Сам гейт-движок (useGate, gateApi, workbench) живёт в @domains/runtime/gate —
 * сюда вынесен только роутинг-фасад, чтобы сохранить contracts.tsx v1 маршрутов.
 */
export { HumanGatePage } from './ui';
