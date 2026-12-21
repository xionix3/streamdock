#!/usr/bin/env node
// Signatur für den App-Store-Build in GitHub Actions, ohne dass ein Zertifikat oder Signaturschlüssel irgendwo liegt:
//   setup   erzeugt auf dem Runner einen Schlüssel, lässt sich von Apple dafür ein Vertriebszertifikat und ein
//           App-Store-Profil ausstellen und legt beides in einen eigenen Schlüsselbund.
//   cleanup widerruft das Zertifikat, löscht das Profil und den Schlüsselbund.
// Der Signaturschlüssel lebt also nur für die Dauer eines Laufs. Zugang: Schlüssel für App Store Connect (Admin).
// Mit PLATFORM=mac dasselbe für den Mac App Store: dazu ein zweites Zertifikat für das Installationspaket (.pkg);
// das Profil liegt dann als Datei bereit (MAC_PROFILE_FILE), die Namen der Zertifikate in SIGN_APP und SIGN_INSTALLER.
// Ausnahme Installationspaket: Apple prüft dessen Zertifikat noch beim Einreichen zur Prüfung (ITMS-90721 „Certificate
// Revoked“ → „Ungültige Binärdatei“, 21. 12. 2026). Deshalb:
//   KEEP_INSTALLER=1 (Läufe, die hochladen)  Installer-Zertifikat bleibt gültig; ist Apples Grenze erreicht, wird das
//                                            älteste frühere Installer-Zertifikat widerrufen (gehört zu einem älteren Build).
//   sonst (nur bauen)                        kein Installer-Zertifikat, das .pkg bleibt unsigniert (wird nicht hochgeladen).
// Umgebung: ASC_KEY_ID, ASC_ISSUER, ASC_KEY_FILE (.p8), BUNDLE_ID, RUNNER_TEMP, PLATFORM (leer = iPhone, mac)
// Übernommen aus Netzblick (scripts/ios-signing.mjs); registriert die App-ID bei Bedarf selbst.
import { createSign, randomBytes } from 'node:crypto';
import { readFileSync, writeFileSync, mkdirSync, existsSync, rmSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { join } from 'node:path';
import { homedir } from 'node:os';

const { ASC_KEY_ID, ASC_ISSUER, ASC_KEY_FILE, BUNDLE_ID = 'at.streamdock.app' } = process.env;
const TMP = process.env.RUNNER_TEMP || '/tmp';
const DIR = join(TMP, 'signing');
const STATE = join(DIR, 'state.json');
const KEYCHAIN = join(DIR, 'streamdock.keychain-db');
const MAC = process.env.PLATFORM === 'mac';
// eigener Name je Plattform: die Läufe für iPhone und Mac räumen einander sonst die Profile weg
const PROFILE_PREFIX = MAC ? 'StreamDock Mac CI' : 'StreamDock CI';
const b64u = (b) => Buffer.from(b).toString('base64url');
const sh = (cmd, args, opt = {}) => execFileSync(cmd, args, { stdio: ['ignore', 'pipe', 'pipe'], encoding: 'utf8', ...opt });

function token() {
  const now = Math.floor(Date.now() / 1000);
  const head = b64u(JSON.stringify({ alg: 'ES256', kid: ASC_KEY_ID, typ: 'JWT' }));
  const body = b64u(JSON.stringify({ iss: ASC_ISSUER, iat: now, exp: now + 600, aud: 'appstoreconnect-v1' }));
  const sig = createSign('sha256').update(`${head}.${body}`).sign({ key: readFileSync(ASC_KEY_FILE, 'utf8'), dsaEncoding: 'ieee-p1363' });
  return `${head}.${body}.${b64u(sig)}`;
}

async function api(method, path, data) {
  const res = await fetch('https://api.appstoreconnect.apple.com/v1' + path, {
    method,
    headers: { authorization: `Bearer ${token()}`, ...(data ? { 'content-type': 'application/json' } : {}) },
    body: data ? JSON.stringify({ data }) : undefined,
  });
  if (res.status === 204) return null;
  const json = await res.json().catch(() => ({}));
  if (!res.ok) {
    const why = (json.errors || []).map((e) => `${e.code}: ${e.detail || e.title}`).join('; ');
    throw new Error(`${method} ${path.split('?')[0]} → ${res.status} ${why}`);
  }
  return json;
}

async function setup() {
  mkdirSync(DIR, { recursive: true });
  const state = {};
  const save = () => writeFileSync(STATE, JSON.stringify(state));

  // alte Profile aus abgebrochenen Läufen entfernen
  const old = await api('GET', `/profiles?filter[name]=${encodeURIComponent(PROFILE_PREFIX)}&limit=50`);
  for (const p of old.data || []) if (p.attributes.name.startsWith(PROFILE_PREFIX)) await api('DELETE', `/profiles/${p.id}`).catch(() => {});

  let bundle = (await api('GET', `/bundleIds?filter[identifier]=${BUNDLE_ID}`)).data.find((b) => b.attributes.identifier === BUNDLE_ID);
  if (!bundle) {
    // Einmalig anlegen: eine App-ID für iPhone, iPad und Mac (UNIVERSAL), ohne Zusatzfähigkeiten
    bundle = (await api('POST', '/bundleIds', { type: 'bundleIds', attributes: { identifier: BUNDLE_ID, name: 'StreamDock', platform: 'UNIVERSAL' } })).data;
    console.log(`App-ID ${BUNDLE_ID} registriert`);
  }

  // Schlüssel und Zertifikatsanfrage nur hier auf dem Runner
  const made = [];
  const issue = async (label, certificateType, keep = false) => {
    const key = join(DIR, `${label}-key.pem`), csr = join(DIR, `${label}-csr.pem`), cer = join(DIR, `${label}.cer`);
    sh('/usr/bin/openssl', ['req', '-new', '-newkey', 'rsa:2048', '-nodes', '-keyout', key, '-out', csr, '-subj', '/CN=StreamDock CI/C=AT']);
    const body = { type: 'certificates', attributes: { certificateType, csrContent: readFileSync(csr, 'utf8') } };
    let c = null;
    for (let tries = 0; !c; tries++) {
      try {
        c = (await api('POST', '/certificates', body)).data;
      } catch (e) {
        // Grenze erreicht (409): nur beim behaltenen Installer-Zertifikat das älteste frühere widerrufen und nochmal
        if (!keep || tries >= 3 || !/→ 409/.test(e.message)) throw e;
        const all = (await api('GET', `/certificates?filter[certificateType]=${certificateType}&limit=50`)).data || [];
        all.sort((a, b) => String(a.attributes.expirationDate).localeCompare(String(b.attributes.expirationDate)));
        if (!all.length) throw e;
        await api('DELETE', `/certificates/${all[0].id}`);
        console.log(`Grenze erreicht: älteres ${certificateType} (gültig bis ${all[0].attributes.expirationDate}) widerrufen`);
      }
    }
    if (keep) { (state.kept ||= []).push(c.id); } else { (state.certificates ||= []).push(c.id); }
    save();
    writeFileSync(cer, Buffer.from(c.attributes.certificateContent, 'base64'));
    console.log(`Zertifikat: ${c.attributes.name} (${c.attributes.certificateType}), gültig bis ${c.attributes.expirationDate}`);
    const subject = sh('/usr/bin/openssl', ['x509', '-inform', 'DER', '-in', cer, '-noout', '-subject', '-nameopt', 'multiline,utf8,-esc_msb']);
    const cn = (subject.match(/commonName\s*=\s*(.+)/) || [])[1]?.trim();
    made.push({ key, csr, cer });
    return { id: c.id, cn };
  };
  const cert = await issue('app', 'DISTRIBUTION');
  const KEEP = process.env.KEEP_INSTALLER === '1' || process.env.KEEP_INSTALLER === 'true';
  const installer = MAC && KEEP ? await issue('installer', 'MAC_INSTALLER_DISTRIBUTION', true) : null;

  const name = `${PROFILE_PREFIX} ${process.env.GITHUB_RUN_ID || Date.now()}`;
  const profile = (await api('POST', '/profiles', {
    type: 'profiles',
    attributes: { name, profileType: MAC ? 'MAC_APP_STORE' : 'IOS_APP_STORE' },
    relationships: { bundleId: { data: { type: 'bundleIds', id: bundle.id } }, certificates: { data: [{ type: 'certificates', id: cert.id }] } },
  })).data;
  state.profile = profile.id; state.profileName = name; state.profileUuid = profile.attributes.uuid; save();
  if (MAC) {
    // wird ins Programm eingebettet (Contents/embedded.provisionprofile), siehe scripts/macstore.sh
    state.profileFile = join(DIR, 'embedded.provisionprofile');
    writeFileSync(state.profileFile, Buffer.from(profile.attributes.profileContent, 'base64'));
  } else {
    for (const d of [join(homedir(), 'Library/MobileDevice/Provisioning Profiles'), join(homedir(), 'Library/Developer/Xcode/UserData/Provisioning Profiles')]) {
      mkdirSync(d, { recursive: true });
      const f = join(d, `${profile.attributes.uuid}.mobileprovision`);
      writeFileSync(f, Buffer.from(profile.attributes.profileContent, 'base64'));
      (state.files ||= []).push(f);
    }
  }
  save();
  console.log(`Profil: ${name} (${profile.attributes.uuid})`);

  // eigener Schlüsselbund nur für diesen Lauf
  const pw = randomBytes(24).toString('hex');
  sh('security', ['create-keychain', '-p', pw, KEYCHAIN]);
  sh('security', ['set-keychain-settings', '-lut', '3600', KEYCHAIN]);
  sh('security', ['unlock-keychain', '-p', pw, KEYCHAIN]);
  for (const m of made) {
    sh('security', ['import', m.key, '-k', KEYCHAIN, '-T', '/usr/bin/codesign', '-T', '/usr/bin/security', '-T', '/usr/bin/productbuild']);
    sh('security', ['import', m.cer, '-k', KEYCHAIN, '-T', '/usr/bin/codesign', '-T', '/usr/bin/productbuild']);
  }
  sh('security', ['set-key-partition-list', '-S', 'apple-tool:,apple:', '-s', '-k', pw, KEYCHAIN]);
  const before = sh('security', ['list-keychains', '-d', 'user']).split('\n').map((l) => l.trim().replace(/^"|"$/g, '')).filter(Boolean);
  sh('security', ['list-keychains', '-d', 'user', '-s', KEYCHAIN, ...before]);
  for (const m of made) { rmSync(m.key, { force: true }); rmSync(m.csr, { force: true }); }
  console.log(sh('security', ['find-identity', '-v', ...(MAC ? [] : ['-p', 'codesigning']), KEYCHAIN]).trim());
  if (MAC && (!cert.cn || (installer && !installer.cn))) throw new Error('Name eines Zertifikats nicht lesbar');
  const env = MAC
    ? `SIGN_APP=${cert.cn}\nSIGN_INSTALLER=${installer ? installer.cn : ''}\nMAC_PROFILE_FILE=${state.profileFile}\n`
    : `SIGN_PROFILE=${name}\n`;
  if (process.env.GITHUB_ENV) writeFileSync(process.env.GITHUB_ENV, env, { flag: 'a' });
}

async function cleanup() {
  if (!existsSync(STATE)) { console.log('nichts aufzuräumen'); return; }
  const state = JSON.parse(readFileSync(STATE, 'utf8'));
  if (state.profile) await api('DELETE', `/profiles/${state.profile}`).then(() => console.log('Profil gelöscht')).catch((e) => console.log('Profil: ' + e.message));
  for (const id of state.certificates || []) await api('DELETE', `/certificates/${id}`).then(() => console.log('Zertifikat widerrufen')).catch((e) => console.log('Zertifikat: ' + e.message));
  if ((state.kept || []).length) console.log('Installer-Zertifikat bleibt gültig (Apple prüft es beim Einreichen)');
  for (const f of state.files || []) rmSync(f, { force: true });
  try { sh('security', ['delete-keychain', KEYCHAIN]); } catch { /* gab es nicht */ }
  rmSync(DIR, { recursive: true, force: true });
}

const cmd = process.argv[2];
if (!ASC_KEY_ID || !ASC_ISSUER || !ASC_KEY_FILE) { console.error('ASC_KEY_ID, ASC_ISSUER und ASC_KEY_FILE fehlen'); process.exit(1); }
(cmd === 'setup' ? setup() : cmd === 'cleanup' ? cleanup() : Promise.reject(new Error('Aufruf: apple-signing.mjs setup|cleanup')))
  .catch((e) => { console.error('Fehler: ' + e.message); process.exit(1); });
