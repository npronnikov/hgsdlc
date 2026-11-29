'use strict';

const fs = require('fs');
const readline = require('readline');
const { agentPrefix, agentBinDir, findCommand, probeCommand, runCommand, ensureAgentPath } = require('./agent-tools');
const { setupGigacode, runGigacodeVersion } = require('./gigacode');
const { formatStatus } = require('./output');
const { installOpenCodeWindows } = require('./opencode-windows');

// Official package names and installation documentation, checked 2026-11-29.
const AGENTS = [
  { id: 'gigacode', label: 'GigaCode', components: [] },
  { id: 'qwen', label: 'Qwen', url: 'https://github.com/QwenLM/qwen-code', components: [
    { command: 'qwen', package: '@qwen-code/qwen-code' },
  ] },
  { id: 'claude', label: 'Claude Code', url: 'https://code.claude.com/docs/en/setup', components: [
    { command: 'claude', package: '@anthropic-ai/claude-code' },
    { command: 'claude-agent-acp', package: '@agentclientprotocol/claude-agent-acp' },
  ] },
  { id: 'codex', label: 'Codex', url: 'https://learn.chatgpt.com/docs/cli', components: [
    { command: 'codex', package: '@openai/codex' },
    { command: 'codex-acp', package: '@agentclientprotocol/codex-acp' },
  ] },
  { id: 'opencode', label: 'OpenCode', url: 'https://opencode.ai/docs/', components: [
    { command: 'opencode', package: '@opencode/cli' },
  ] },
];

function setupUsage() {
  console.log(`Usage: hgsdlc setup [--agent <id>]

Choose and install a coding agent and its ACP adapter, when required.
Agents: gigacode, qwen, claude, codex, opencode.
Without --agent, an interactive terminal is required. Enter cancels.
Existing working components are preserved; setup does not update agents.
Runtime settings and authentication are not changed.
New npm installations require Node.js 22+ and npm.

Options:
  --agent <id>    Install the selected agent without a menu
  -h, --help      Show this help

Examples:
  hgsdlc setup
  hgsdlc setup --agent codex`);
}

async function selectAgent(options = {}) {
  const input = options.input || process.stdin;
  const output = options.output || process.stdout;
  if (!input.isTTY || !output.isTTY) throw new Error('Without an interactive terminal, use hgsdlc setup --agent <gigacode|qwen|claude|codex|opencode>.');
  output.write('Выберите coding agent для установки:\n');
  AGENTS.forEach((agent, index) => output.write(`  ${index + 1}. ${agent.label}\n`));
  return new Promise(resolve => {
    const rl = readline.createInterface({ input, output });
    const finish = id => {
      rl.removeListener('line', onLine);
      rl.removeListener('close', onCancel);
      rl.removeListener('SIGINT', onCancel);
      rl.close();
      resolve(id);
    };
    const onCancel = () => finish(null);
    const onLine = line => {
      const answer = line.trim().toLowerCase();
      if (!answer) return finish(null);
      const agent = AGENTS.find((item, index) => item.id === answer || String(index + 1) === answer);
      if (agent) return finish(agent.id);
      output.write('Введите номер от 1 до 5 или имя агента.\n');
      rl.prompt();
    };
    rl.on('line', onLine);
    rl.once('close', onCancel);
    rl.once('SIGINT', onCancel);
    rl.setPrompt('Агент [Enter — отмена]: ');
    rl.prompt();
  });
}

async function setupAgent(args, embeddedBaseUrl, options = {}) {
  if (args.length === 1 && ['-h', '--help'].includes(args[0])) return setupUsage();
  let id;
  if (args.length) {
    if (args.length !== 2 || args[0] !== '--agent') throw new Error('Unknown setup option or missing agent. Use hgsdlc setup --help.');
    id = args[1];
    if (!AGENTS.some(agent => agent.id === id)) throw new Error(`Unknown agent: ${id}. Use hgsdlc setup --help.`);
  } else {
    id = await selectAgent(options);
    if (!id) { console.log('Setup cancelled; no agent installed.'); return; }
  }
  const agent = AGENTS.find(item => item.id === id);
  if (id === 'gigacode') {
    await setupGigacode(embeddedBaseUrl);
  } else {
    // Inspect all components before installing; never shadow a broken executable.
    const missing = agent.components.filter(component => {
      const installed = probeCommand(component.command);
      if (installed) console.log(`${component.command} ${installed.version} is already installed at ${installed.executable}`);
      return !installed;
    });
    if (missing.length) {
      if (!['linux', 'darwin', 'win32'].includes(process.platform) || !['x64', 'arm64'].includes(process.arch)) {
        throw new Error(`${agent.label} automatic installation is unavailable for ${process.platform}-${process.arch}. See ${agent.url}`);
      }
      if (id === 'opencode' && process.platform === 'win32') {
        await installOpenCodeWindows();
      } else {
        if (Number(process.versions.node.split('.')[0]) < 22) throw new Error('Installing coding agents requires Node.js 22+. Update Node.js and retry setup.');
        const npm = findCommand('npm');
        if (!npm || !probeCommand('npm')) throw new Error('npm is required to install this agent. Install npm and retry setup.');
        console.log(`Installing ${agent.label} from official npm packages (${agent.url})`);
        const packages = missing.map(component => component.package + '@latest');
        const result = runCommand(npm, ['install', '--global', '--prefix', agentPrefix(), '--engine-strict', '--no-audit', '--no-fund', ...packages], {
          stdio: 'inherit', timeout: 10 * 60 * 1000,
        });
        if (result.status !== 0) throw new Error(`${agent.label} installation failed${result.error ? ': ' + result.error.message : ` (exit ${result.status})`}. Retry setup after resolving the installer error.`);
      }
      for (const component of missing) {
        if (!probeCommand(component.command)) throw new Error(`Installation did not provide ${component.command}; --version could not be checked.`);
      }
    }
    if (fs.existsSync(agentBinDir())) ensureAgentPath();
  }
  console.log(`Setup complete: ${agent.label}. Authenticate with the provider before using it.`);
  if (agent.url) console.log(`Installation/authentication documentation: ${agent.url}`);
  console.log('Select the agent manually in Settings -> Runtime, then Load Defaults and save. Runtime settings were not changed.');
  if (id === 'codex' || id === 'claude') {
    const command = id === 'codex' ? 'codex-acp' : 'claude-agent-acp';
    console.log(`After Load Defaults, set launch command: ${command}`);
    console.log('This uses the installed adapter; the default npx command may download a separate copy.');
  }
}

function reportAgents() {
  runGigacodeVersion();
  for (const agent of AGENTS.filter(item => item.id !== 'gigacode')) {
    for (const component of agent.components) {
      try {
        const found = probeCommand(component.command);
        console.log(found
          ? `${formatStatus('OK')} ${component.command}: ${found.version} (${found.executable})`
          : `${formatStatus('OPTIONAL')} ${component.command}: missing (hgsdlc setup --agent ${agent.id})`);
      } catch (error) {
        console.log(`${formatStatus('OPTIONAL')} ${error.message}`);
      }
    }
  }
}

module.exports = { setupAgent, selectAgent, reportAgents };
