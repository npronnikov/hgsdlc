import { expect, it } from 'vitest';
import { getAgentConfiguration } from './settingsDefaults';

it('ignores legacy settings in the model catalog key and preserves the launch command and login shell', () => {
  const agent = { coding_agent: 'codex' };
  const legacy = { ...agent, agent_settings_json_enabled: true, agent_settings_json: '{"model":"legacy"}' };
  const configuration = getAgentConfiguration(agent);
  expect(configuration?.launchCommand).toBe('npx -y @agentclientprotocol/codex-acp');
  expect(getAgentConfiguration(legacy)).toEqual(configuration);
  expect(getAgentConfiguration({ ...agent, agent_login_shell_enabled: false })?.key).not.toBe(configuration?.key);
});
