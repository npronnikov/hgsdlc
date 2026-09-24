'use strict';

const readline = require('readline');

async function confirmUpdate({ localVersion, remoteVersion }, options = {}) {
  const input = options.input || process.stdin;
  const output = options.output || process.stdout;
  if (!input.isTTY || !output.isTTY) {
    output.write(`Доступна новая версия ${remoteVersion}; используется локальная ${localVersion}. `
      + 'Для обновления запустите hgsdlc run в интерактивном терминале.\n');
    return false;
  }

  return new Promise((resolve, reject) => {
    const rl = readline.createInterface({ input, output });
    const question = 'Скачать и запустить новую версию? Да / Нет [Нет]: ';
    const finish = (answer, error) => {
      rl.removeListener('line', onLine);
      rl.removeListener('close', onCancel);
      rl.removeListener('SIGINT', onCancel);
      rl.close();
      if (error) reject(error);
      else resolve(answer);
    };
    const onCancel = () => finish(false, new Error('Запуск отменён. Обновление не скачано.'));
    const onLine = (line) => {
      const answer = line.trim().toLowerCase();
      if (['да', 'д', 'yes', 'y'].includes(answer)) {
        finish(true);
      } else if (['', 'нет', 'н', 'no', 'n'].includes(answer)) {
        finish(false);
      } else {
        output.write('Введите «Да» или «Нет».\n');
        rl.prompt();
      }
    };
    rl.on('line', onLine);
    rl.once('close', onCancel);
    rl.once('SIGINT', onCancel);
    output.write(`Локальная версия: ${localVersion}. Доступна новая версия: ${remoteVersion}.\n`);
    rl.setPrompt(question);
    rl.prompt();
  });
}

module.exports = { confirmUpdate };
