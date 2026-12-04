// Parking Messenger PC service.
// Holds a WhatsApp "linked device" session for your own number and sends parking messages
// (text + location pin) when the phone app asks. Runs its own ngrok tunnel on its own account,
// fully separate from the AC server.
import http from 'node:http';
import fs from 'node:fs';
import path from 'node:path';
import crypto from 'node:crypto';
import { spawn, spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import pino from 'pino';
import makeWASocket, {
    Browsers,
    DisconnectReason,
    fetchLatestBaileysVersion,
    useMultiFileAuthState,
} from '@whiskeysockets/baileys';

const VERSION = '1.0.0';
const DIR = path.dirname(fileURLToPath(import.meta.url));
const CONFIG_PATH = path.join(DIR, 'config.json');
const AUTH_DIR = path.join(DIR, 'auth');
const LOG_DIR = path.join(DIR, 'logs');
const LOG_PATH = path.join(LOG_DIR, 'server.log');
const NGROK_CONFIG = path.join(DIR, 'ngrok.yml');

// ---------- config ----------
function loadConfig() {
    let cfg = {};
    if (fs.existsSync(CONFIG_PATH)) cfg = JSON.parse(fs.readFileSync(CONFIG_PATH, 'utf8'));
    let changed = false;
    if (!cfg.port) { cfg.port = 3077; changed = true; }
    if (!cfg.apiKey) { cfg.apiKey = crypto.randomBytes(24).toString('base64url'); changed = true; }
    if (!cfg.ngrok) { cfg.ngrok = { authtoken: '', domain: '' }; changed = true; }
    if (changed) fs.writeFileSync(CONFIG_PATH, JSON.stringify(cfg, null, 2));
    return cfg;
}
const config = loadConfig();
const publicUrl = () => (config.ngrok.domain ? `https://${config.ngrok.domain.replace(/^https?:\/\//, '').replace(/\/$/, '')}` : '');

if (process.argv.includes('--info')) {
    console.log('\nParking Messenger server');
    console.log('  Server address : ' + (publicUrl() || '(set ngrok.domain in config.json)'));
    console.log('  Secret key     : ' + config.apiKey);
    console.log('  Local address  : http://127.0.0.1:' + config.port + '\n');
    process.exit(0);
}

// ---------- logging ----------
fs.mkdirSync(LOG_DIR, { recursive: true });
function log(...parts) {
    const line = `${new Date().toISOString()} ${parts.map(p => (typeof p === 'string' ? p : JSON.stringify(p))).join(' ')}`;
    console.log(line);
    try {
        if (fs.existsSync(LOG_PATH) && fs.statSync(LOG_PATH).size > 1_000_000) fs.renameSync(LOG_PATH, LOG_PATH + '.old');
        fs.appendFileSync(LOG_PATH, line + '\n');
    } catch { /* logging must never crash the server */ }
}

// ---------- WhatsApp ----------
const wa = {
    sock: null,
    state: 'not_linked', // not_linked | connecting | pairing | linked
    account: '',
    qrReady: null, // resolves when the socket is ready to request a pairing code
    pairingUntil: 0,
};

function isRegistered() {
    try {
        const creds = JSON.parse(fs.readFileSync(path.join(AUTH_DIR, 'creds.json'), 'utf8'));
        return !!creds.registered;
    } catch { return false; }
}

async function startWhatsApp() {
    if (wa.sock) return;
    const { state, saveCreds } = await useMultiFileAuthState(AUTH_DIR);
    let version;
    try { ({ version } = await fetchLatestBaileysVersion()); } catch { /* use the library default */ }
    let resolveQr;
    wa.qrReady = new Promise(r => { resolveQr = r; });
    wa.state = state.creds.registered ? 'connecting' : 'pairing';

    const sock = makeWASocket({
        auth: state,
        version,
        browser: Browsers.windows('Chrome'),
        logger: pino({ level: 'silent' }),
        markOnlineOnConnect: false, // keep your phone getting notifications as usual
        syncFullHistory: false,
    });
    wa.sock = sock;
    sock.ev.on('creds.update', saveCreds);
    sock.ev.on('connection.update', ({ connection, lastDisconnect, qr }) => {
        if (qr) resolveQr();
        if (connection === 'open') {
            wa.state = 'linked';
            wa.account = (sock.user?.id || '').split(':')[0].split('@')[0];
            log('WhatsApp linked as', wa.account);
        }
        if (connection === 'close') {
            const code = lastDisconnect?.error?.output?.statusCode;
            wa.sock = null;
            if (code === DisconnectReason.loggedOut) {
                log('WhatsApp logged out (unlinked from the phone)');
                fs.rmSync(AUTH_DIR, { recursive: true, force: true });
                wa.state = 'not_linked';
                wa.account = '';
                return;
            }
            const stillPairing = Date.now() < wa.pairingUntil;
            if (isRegistered() || stillPairing) {
                log('WhatsApp connection closed, code', code, '- reconnecting');
                wa.state = 'connecting';
                setTimeout(() => startWhatsApp().catch(e => log('reconnect failed', e.message)), code === DisconnectReason.restartRequired ? 0 : 3000);
            } else {
                wa.state = 'not_linked';
            }
        }
    });
}

async function requestPairingCode(phone) {
    if (isRegistered() && wa.state === 'linked') throw httpError(409, 'WhatsApp is already linked. Unlink first.');
    // A half-finished earlier attempt leaves unregistered creds behind: start clean
    if (!isRegistered()) {
        if (wa.sock) { try { wa.sock.end(undefined); } catch { /* ignore */ } wa.sock = null; }
        fs.rmSync(AUTH_DIR, { recursive: true, force: true });
    }
    wa.pairingUntil = Date.now() + 5 * 60_000;
    await startWhatsApp();
    await Promise.race([wa.qrReady, sleep(20_000).then(() => { throw httpError(504, 'WhatsApp did not answer. Check the PC\'s internet.'); })]);
    const code = await wa.sock.requestPairingCode(phone);
    log('Pairing code issued for', mask(phone));
    return code.length === 8 ? `${code.slice(0, 4)}-${code.slice(4)}` : code;
}

async function unlink() {
    if (wa.sock) {
        try { await wa.sock.logout(); } catch { /* already gone */ }
        wa.sock = null;
    }
    fs.rmSync(AUTH_DIR, { recursive: true, force: true });
    wa.state = 'not_linked';
    wa.account = '';
    log('WhatsApp unlinked');
}

async function resolveJid(phone) {
    const found = await wa.sock.onWhatsApp(phone);
    const hit = found?.find(r => r.exists);
    return hit ? hit.jid : null;
}

async function sendParking({ recipients, text, lat, lng, address, place }) {
    if (wa.state !== 'linked' || !wa.sock) throw httpError(503, 'WhatsApp is not linked on the PC.');
    if (!Array.isArray(recipients) || recipients.length === 0) throw httpError(400, 'No recipients.');
    const hasPin = Number.isFinite(lat) && Number.isFinite(lng);
    const results = [];
    for (const r of recipients) {
        const phone = String(r.phone || '').replace(/\D/g, '');
        try {
            if (phone.length < 8) throw new Error('Bad phone number');
            const jid = await resolveJid(phone);
            if (!jid) throw new Error('Not on WhatsApp');
            if (text) await wa.sock.sendMessage(jid, { text });
            if (hasPin) {
                await wa.sock.sendMessage(jid, {
                    location: { degreesLatitude: lat, degreesLongitude: lng, name: place || undefined, address: address || undefined },
                });
            }
            results.push({ name: r.name, phone, ok: true });
        } catch (e) {
            results.push({ name: r.name, phone, ok: false, error: e.message });
        }
    }
    log('Sent parking message:', results.map(r => `${r.name || mask(r.phone)}=${r.ok ? 'ok' : r.error}`).join(', '));
    return results;
}

// ---------- HTTP ----------
function httpError(status, message) { const e = new Error(message); e.status = status; return e; }
const sleep = ms => new Promise(r => setTimeout(r, ms));
const mask = p => String(p).replace(/\d(?=\d{3})/g, '•');

function authorized(req) {
    const given = Buffer.from(String(req.headers['x-api-key'] || ''));
    const want = Buffer.from(config.apiKey);
    return given.length === want.length && crypto.timingSafeEqual(given, want);
}

async function readJson(req) {
    let body = '';
    for await (const chunk of req) {
        body += chunk;
        if (body.length > 64_000) throw httpError(413, 'Too large');
    }
    if (!body) return {};
    try { return JSON.parse(body); } catch { throw httpError(400, 'Bad JSON'); }
}

function reply(res, status, data) {
    res.writeHead(status, { 'Content-Type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify(data));
}

const server = http.createServer(async (req, res) => {
    const url = new URL(req.url, 'http://x');
    const route = `${req.method} ${url.pathname.replace(/\/+$/, '') || '/'}`;
    try {
        if (route === 'GET /health') return reply(res, 200, { ok: true, service: 'parking-messenger', version: VERSION });
        if (!authorized(req)) throw httpError(401, 'Wrong secret key');

        if (route === 'GET /status') {
            return reply(res, 200, { ok: true, version: VERSION, whatsapp: wa.state, account: wa.account, publicUrl: publicUrl() });
        }
        if (route === 'POST /link') {
            const { phone } = await readJson(req);
            const digits = String(phone || '').replace(/\D/g, '');
            if (digits.length < 8) throw httpError(400, 'Enter your full number with country code');
            return reply(res, 200, { ok: true, code: await requestPairingCode(digits) });
        }
        if (route === 'POST /unlink') {
            await unlink();
            return reply(res, 200, { ok: true });
        }
        if (route === 'POST /send') {
            const body = await readJson(req);
            const results = await sendParking({ ...body, lat: Number(body.lat), lng: Number(body.lng) });
            return reply(res, 200, { ok: results.every(r => r.ok), results });
        }
        if (route === 'POST /check') {
            const { phone } = await readJson(req);
            if (wa.state !== 'linked') throw httpError(503, 'WhatsApp is not linked on the PC.');
            return reply(res, 200, { ok: true, onWhatsApp: !!(await resolveJid(String(phone || '').replace(/\D/g, ''))) });
        }
        throw httpError(404, 'Not found');
    } catch (e) {
        if (!e.status) log('Error on', route, e.stack || e.message);
        reply(res, e.status || 500, { ok: false, error: e.message });
    }
});

// ---------- ngrok (own account, own config: never touches the AC server's tunnel) ----------
let ngrokProc = null;
function findNgrok() {
    const candidates = [
        path.join(DIR, 'ngrok.exe'),
        path.join(process.env.LOCALAPPDATA || '', 'Microsoft', 'WinGet', 'Links', 'ngrok.exe'),
    ];
    for (const c of candidates) if (fs.existsSync(c)) return c;
    const which = spawnSync('where', ['ngrok'], { encoding: 'utf8', windowsHide: true });
    return which.status === 0 ? which.stdout.split(/\r?\n/)[0].trim() : null;
}

function startNgrok() {
    const { authtoken, domain } = config.ngrok;
    if (!authtoken || !domain) {
        log('ngrok not set up yet (config.json → ngrok.authtoken / ngrok.domain). Running local only.');
        return;
    }
    const bin = findNgrok();
    if (!bin) { log('ngrok.exe not found. Install it (winget install ngrok.ngrok) or put ngrok.exe next to server.js.'); return; }
    // Separate config file so the AC server's ngrok account and its 4040 inspector are untouched
    fs.writeFileSync(NGROK_CONFIG, `version: "3"\nagent:\n  authtoken: ${authtoken}\n  web_addr: 127.0.0.1:4077\n`);
    const host = domain.replace(/^https?:\/\//, '').replace(/\/$/, '');
    ngrokProc = spawn(bin, ['http', String(config.port), '--url', `https://${host}`, '--config', NGROK_CONFIG, '--log', 'stdout', '--log-level', 'warn'], { windowsHide: true });
    log('ngrok started for', `https://${host}`);
    ngrokProc.stdout.on('data', d => log('ngrok:', d.toString().trim()));
    ngrokProc.stderr.on('data', d => log('ngrok:', d.toString().trim()));
    ngrokProc.on('exit', code => {
        log('ngrok exited with', code, '- restarting in 10s');
        ngrokProc = null;
        setTimeout(startNgrok, 10_000);
    });
}

function shutdown() {
    if (ngrokProc) { ngrokProc.removeAllListeners('exit'); ngrokProc.kill(); }
    process.exit(0);
}
process.on('SIGINT', shutdown);
process.on('SIGTERM', shutdown);
process.on('unhandledRejection', e => log('Unhandled:', e?.stack || String(e)));

server.on('error', e => {
    if (e.code === 'EADDRINUSE') { log(`Port ${config.port} is busy: the server is probably already running.`); process.exit(1); }
    throw e;
});
server.listen(config.port, '127.0.0.1', () => {
    log(`Parking Messenger server ${VERSION} on http://127.0.0.1:${config.port}`);
    startNgrok();
    if (isRegistered()) startWhatsApp().catch(e => log('WhatsApp start failed', e.message));
    else log('WhatsApp not linked yet: link it from the app (Settings → WhatsApp → Link).');
});
