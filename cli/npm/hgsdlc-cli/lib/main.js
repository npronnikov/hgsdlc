'use strict';

const packageJson = require('../package.json');

const {
  cmdConfigure,
  cmdDoctor,
  cmdInstall,
  cmdLogs,
  cmdRun,
  cmdSetup,
  cmdStop,
  cmdUninstall,
  updateCli,
} = require('./commands');
const { die, usage } = require('./output');

async function main(argv, options = {}) {
  const embeddedBaseUrl = options.embeddedBaseUrl || '';
  const args = argv.slice(2);
  const [command] = args;
  if (!command || command === '-h' || command === '--help') {
    usage();
    return;
  }
  if (command === 'version' || command === '-v' || command === '--version') {
    console.log(`hgsdlc ${packageJson.version}`);
    return;
  }
  if (command === 'configure' || command === 'config') {
    await cmdConfigure(args.slice(1));
    return;
  }
  if (command === 'install') {
    await cmdInstall(embeddedBaseUrl, args.slice(1));
    return;
  }
  if (command === 'uninstall') {
    cmdUninstall(args.slice(1));
    return;
  }
  if (command === 'run') {
    await cmdRun(embeddedBaseUrl, args.slice(1));
    return;
  }
  if (command === 'logs') {
    await cmdLogs(args.slice(1));
    return;
  }
  if (command === 'stop') {
    await cmdStop(args.slice(1));
    return;
  }
  if (command === 'gigacode') {
    die('unknown command: gigacode');
  }
  if (command === 'setup') {
    await cmdSetup(embeddedBaseUrl, args.slice(1));
    return;
  }
  if (command === 'doctor') {
    process.exitCode = await cmdDoctor(embeddedBaseUrl);
    return;
  }
  if (command === 'update') {
    const updateArgs = args.slice(1);
    if (updateArgs.length > 0) {
      die(`unknown update option: ${updateArgs[0]}`);
    }
    await updateCli(embeddedBaseUrl, packageJson);
    return;
  }
  die(`unknown command: ${command}`);
}

module.exports = {
  main,
};
