const test = require('node:test');
const assert = require('node:assert');
const fs = require('node:fs');
const path = require('node:path');
const gestisci = require('./issues.js');

const corpo = (area, versione) => `### Area\r\n\r\n${area}\r\n\r\n### Versione dell'app\r\n\r\n${versione}\r\n`;

async function esegui({ eventName = 'issues', action = 'opened', labels = [], body = '', comment }) {
  const fatte = [];
  const nota = (nome) => async (a) => fatte.push([nome, a.labels ?? a.name ?? a.body]);
  const github = {
    rest: {
      issues: { addLabels: nota('add'), removeLabel: nota('remove'), createComment: nota('comment') },
      repos: { getLatestRelease: async () => ({ data: { tag_name: 'v0.12.0', html_url: 'u' } }) },
    },
  };
  const issue = { number: 1, title: 't', body, user: { login: 'a', type: 'User' }, labels: labels.map((name) => ({ name })) };
  await gestisci({ github, context: { eventName, repo: {}, payload: { action, issue, comment } } });
  return fatte;
}

test('area dal modulo e avviso di versione vecchia', async () => {
  const fatte = await esegui({ body: corpo('Accesso e PIN', '0.11.0') });
  assert.deepStrictEqual(fatte[0], ['add', ['area: accesso']]);
  assert.match(fatte[1][1], /0\.12\.0/);
});

test('versione aggiornata: nessun commento', async () => {
  assert.strictEqual((await esegui({ body: corpo('Altro / non so', '0.12.0') })).length, 0);
});

test('dati personali riconosciuti', () => {
  for (const t of ['RSSMRA80A01H501U', 'scrivi a mario@posta.it', 'tel 333 1234567', 'IT60X0542811101000000123456']) {
    assert.ok(gestisci.datiPersonali(t).length, t);
  }
  for (const t of ['Pixel 9a, Android 16, 0.11.0', 'errore 404 alle 10:30 del 22/12/2026', 'https://x.it/3331234567']) {
    assert.deepStrictEqual(gestisci.datiPersonali(t), [], t);
  }
});

test('la risposta di chi ha aperto toglie l’attesa', async () => {
  const fatte = await esegui({
    eventName: 'issue_comment',
    action: 'created',
    labels: ['in attesa di risposta', 'inattiva'],
    comment: { body: 'ecco', user: { login: 'a', type: 'User' } },
  });
  assert.deepStrictEqual(fatte.map((f) => f[0]), ['remove', 'remove', 'add']);
});

test('ogni area dei moduli ha la sua etichetta', () => {
  const modulo = fs.readFileSync(path.join(__dirname, '../ISSUE_TEMPLATE/1-problema.yml'), 'utf8');
  const opzioni = modulo.split('options:\n')[1].split('    validations')[0].trim().split('\n').map((r) => r.trim().slice(2));
  assert.deepStrictEqual(opzioni.filter((o) => !gestisci.AREE[o]), ['Altro / non so']);
});
