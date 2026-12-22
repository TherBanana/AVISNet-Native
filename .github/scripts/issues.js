// Automazione delle issue: etichette, avviso sui dati personali, versione vecchia, risposte attese.
// Usato da .github/workflows/issues.yml.

const AREE = {
  'Accesso e PIN': 'area: accesso',
  'Tessera e profilo': 'area: tessera',
  'Prenotazione donazioni': 'area: prenotazioni',
  'Prenotazione esami': 'area: prenotazioni',
  'Elenco esami': 'area: esami',
  'Scelte e disponibilità': 'area: scelte',
  'Notifiche e avvisi': 'area: notifiche',
  'Modulistica': 'area: modulistica',
  'Blocco dell’app': 'area: blocco app',
};

const DATI = 'dati personali';
const ATTESA = 'in attesa di risposta';
const INATTIVA = 'inattiva';
const MARCA_DATI = '<!-- avviso-dati -->';

// Testo scritto sotto il titolo "### campo" di un modulo.
function campo(body, nome) {
  const blocchi = (body || '').replace(/\r/g, '').split(/^### /m);
  const blocco = blocchi.find((b) => b.startsWith(nome + '\n'));
  return blocco ? blocco.slice(nome.length).trim() : '';
}

function datiPersonali(testo) {
  const pulito = (testo || '')
    .replace(/https?:\/\/\S+/g, ' ')
    .replace(/\S+@(users\.noreply\.github\.com|example\.(com|org|it))/gi, ' ');
  const trovati = [];
  if (/\b[A-Z]{6}\d{2}[A-EHLMPRST]\d{2}[A-Z]\d{3}[A-Z]\b/i.test(pulito)) trovati.push('un codice fiscale');
  if (/[\w.+-]+@[\w-]+(\.[\w-]+)*\.[a-z]{2,}/i.test(pulito)) trovati.push('un indirizzo email');
  if (/(?<![\w.])(\+39[\s.]?)?3\d{2}[\s.-]?\d{3}[\s.-]?\d{3,4}(?![\w.])/.test(pulito)) trovati.push('un numero di telefono');
  if (/\bIT\d{2}[\s]?[A-Z][\s]?(\d[\s]?){10}([A-Z0-9][\s]?){12}/i.test(pulito)) trovati.push('un IBAN');
  return trovati;
}

function piuVecchia(a, b) {
  const n = (v) => v.split('.').map(Number);
  const [x, y] = [n(a), n(b)];
  for (let i = 0; i < 3; i++) if (x[i] !== y[i]) return x[i] < y[i];
  return false;
}

async function gestisci({ github, context }) {
  const { eventName, payload } = context;
  const { issue, comment, action } = payload;
  if (issue.pull_request) return;
  const base = { ...context.repo, issue_number: issue.number };
  const etichette = new Set(issue.labels.map((l) => l.name));

  const aggiungi = (nomi) => github.rest.issues.addLabels({ ...base, labels: nomi });
  const togli = async (nome) => {
    if (!etichette.has(nome)) return;
    await github.rest.issues.removeLabel({ ...base, name: nome }).catch((e) => {
      if (e.status !== 404) throw e;
    });
  };
  const commenta = (body) => github.rest.issues.createComment({ ...base, body });

  const daUnBot = (comment ? comment.user : issue.user).type === 'Bot';
  if (daUnBot) return;

  const testo = comment ? comment.body : `${issue.title}\n${issue.body || ''}`;
  const trovati = datiPersonali(testo);
  if (trovati.length) {
    await aggiungi([DATI]);
    if (!etichette.has(DATI)) {
      await commenta(
        `${MARCA_DATI}\n⚠️ Qui sembra esserci ${trovati.join(' e ')}. Questa pagina è pubblica: ` +
          `modifica il testo (menu **⋯ → Edit**) e toglilo. La versione precedente resta nella cronologia delle ` +
          `modifiche: puoi cancellarla da lì (**edited → Delete revision from history**).\n\n` +
          `Messaggio automatico: se è un falso allarme, ignoralo.`,
      );
    }
  } else if (action === 'edited' && eventName === 'issues') {
    await togli(DATI);
  }

  if (eventName === 'issue_comment') {
    // La persona che ha aperto la issue ha risposto: non si aspetta più.
    if (action === 'created' && comment.user.login === issue.user.login && etichette.has(ATTESA)) {
      await togli(ATTESA);
      await togli(INATTIVA);
      await aggiungi(['da valutare']);
    }
    return;
  }

  const area = AREE[campo(issue.body, 'Area')];
  if (area) await aggiungi([area]);

  if (action !== 'opened') return;
  const versione = campo(issue.body, "Versione dell'app").match(/\d+\.\d+\.\d+/)?.[0];
  if (!versione) return;
  const release = await github.rest.repos.getLatestRelease(context.repo).catch((e) => {
    if (e.status !== 404) throw e;
  });
  const ultima = release?.data.tag_name.match(/\d+\.\d+\.\d+/)?.[0];
  if (ultima && piuVecchia(versione, ultima)) {
    await commenta(
      `Grazie. Usi la versione ${versione}, l'ultima è la [${ultima}](${release.data.html_url}): ` +
        `se puoi, aggiorna e scrivi qui se succede ancora.\n\nMessaggio automatico.`,
    );
  }
}

module.exports = gestisci;
Object.assign(module.exports, { campo, datiPersonali, piuVecchia, AREE });
