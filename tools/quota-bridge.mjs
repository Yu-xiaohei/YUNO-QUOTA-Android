// Optional, read-only companion. The native clients retain their own logins.
import { spawn } from 'node:child_process';
import { timingSafeEqual, X509Certificate } from 'node:crypto';
import { createServer, request } from 'node:https';
import { createInterface } from 'node:readline';
import { pathToFileURL } from 'node:url';

export function projectUsage(mode, input, capturedAt) {
  const codex = mode === 'codex';
  const field = codex ? 'rateLimits' : 'rate_limits';
  const bucket = codex ? input?.rateLimitsByLimitId?.codex ?? input?.rateLimits : input?.rate_limits;
  const pct = codex ? 'usedPercent' : 'used_percentage';
  const reset = codex ? 'resetsAt' : 'resets_at';
  const windows = {};
  for (const key of codex ? ['primary', 'secondary'] : ['five_hour', 'seven_day']) {
    const row = bucket?.[key];
    if (!row || !Number.isSafeInteger(row[reset]) || row[reset] <= capturedAt) continue;
    if (!Number.isFinite(row[pct]) || row[pct] < 0 || row[pct] > 100) throw Error('Invalid percentage');
    windows[key] = { [pct]: row[pct], [reset]: row[reset] };
    if (codex) {
      const duration = row.windowDurationMins;
      if (!Number.isSafeInteger(duration) || duration < 1 || duration > 525600) throw Error('Invalid duration');
      windows[key].windowDurationMins = duration;
    }
  }
  if (!Object.keys(windows).length) throw Error('No current quota window');
  const sample = { capturedAt, [field]: windows };
  if (codex) {
    const balance = bucket.credits?.balance;
    if (bucket.credits?.unlimited === false && /^(?:0|[1-9]\d*)(?:\.\d+)?$/.test(String(balance)) &&
        Number.isFinite(Number(balance))) sample.credits = Number(balance);
    const count = input?.rateLimitResetCredits?.availableCount;
    if (Number.isSafeInteger(count) && count >= 0) sample.resetCount = count;
  }
  return sample;
}

async function readCodex() {
  // Only fixed arguments are passed to the Windows command shim. No user paths enter the shell.
  const win = process.platform === 'win32';
  const server = spawn(win ? 'cmd.exe' : 'codex',
    win ? ['/d', '/c', 'codex app-server --listen stdio://'] : ['app-server', '--listen', 'stdio://'],
    { windowsHide: true, stdio: ['pipe', 'pipe', 'ignore'] });
  const lines = createInterface({ input: server.stdout });
  const stop = () => {
    lines.close();
    server.stdin.end();
    server.stdout.destroy();
    if (server.exitCode === null) server.kill();
  };
  server.once('error', stop);
  server.stdin.once('error', stop);
  const timer = setTimeout(stop, 20000);
  const send = data => server.stdin.write(JSON.stringify(data) + '\n');
  try {
    send({ id: 1, method: 'initialize', params: { clientInfo: { name: 'yuno_quota', version: '1.0.0' } } });
    for await (const line of lines) {
      const msg = JSON.parse(line);
      if (msg.error && (msg.id === 1 || msg.id === 2)) break;
      if (msg.id === 1 && msg.result) {
        send({ method: 'initialized' });
        send({ id: 2, method: 'account/rateLimits/read' });
      }
      if (msg.id === 2 && msg.result) return msg.result;
    }
    throw Error('No rate limits');
  } finally {
    clearTimeout(timer);
    stop();
  }
}

async function jsonInput(stream, limit) {
  let text = '';
  stream.setEncoding('utf8');
  for await (const chunk of stream) {
    text += chunk;
    if (text.length > limit) throw Error('Input too large');
  }
  return JSON.parse(text);
}

const now = () => Math.floor(Date.now() / 1000);
function matches(auth, key) {
  const value = Buffer.from(auth ?? '');
  const expected = Buffer.from(`Bearer ${key}`);
  return value.length === expected.length && timingSafeEqual(value, expected);
}

export function quotaApi(reader, fetchCodex = readCodex) {
  let claude, pending, codex, retryAt = 0;
  return {
    publishClaude(input) {
      claude = projectUsage('claude', input, now());
    },
    async read(method, path, auth) {
      if (!matches(auth, reader)) return { status: 401 };
      if (method !== 'GET') return { status: 405 };
      if (path === '/v1/claude') {
        if (!claude || !Object.values(claude.rate_limits).some(w => w.resets_at > now())) return { status: 503 };
        return { status: 200, body: claude };
      }
      if (path !== '/v1/codex') return { status: 404 };
      if (!pending && now() >= retryAt) {
        pending = fetchCodex()
          .then(value => { codex = projectUsage('codex', value, now()); })
          .catch(() => { codex = undefined; })
          .finally(() => { retryAt = now() + 15; pending = undefined; });
      }
      await pending;
      return codex ? { status: 200, body: codex } : { status: 503 };
    }
  };
}

export function serve(config, fetchCodex) {
  const { address, cert, key, reader, feed } = config;
  if (![reader, feed].every(v => /^[A-Za-z0-9_-]{43}$/.test(v)) || reader === feed) throw Error('Invalid pairing');
  const api = quotaApi(reader, fetchCodex);
  const server = createServer({
    cert: new X509Certificate(Buffer.from(cert, 'base64')).toString(),
    key: Buffer.from(key, 'base64').toString(), minVersion: 'TLSv1.2',
    headersTimeout: 8000, requestTimeout: 10000, maxHeaderSize: 4096,
  }, async (req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    res.setHeader('Content-Type', 'application/json');
    const auth = req.headers.authorization;
    try {
      if (req.method === 'POST' && req.url === '/local/claude' &&
          req.socket.remoteAddress === address && matches(auth, feed)) {
        api.publishClaude(await jsonInput(req, 4096));
        res.writeHead(204).end();
        return;
      }
      const { status, body } = await api.read(req.method, req.url, auth);
      res.writeHead(status).end(JSON.stringify(body ?? {}));
    } catch {
      res.writeHead(400).end('{}');
    }
  });
  server.maxConnections = 12;
  server.setTimeout(25000);
  return server;
}

async function sendClaude({ address, cert, feed, status }) {
  const data = projectUsage('claude', JSON.parse(status), now());
  await new Promise((resolve, reject) => {
    const req = request({
      host: address, port: 8767, path: '/local/claude', method: 'POST',
      ca: new X509Certificate(Buffer.from(cert, 'base64')).toString(),
      headers: { Authorization: `Bearer ${feed}`, 'Content-Type': 'application/json' },
    }, res => {
      res.resume();
      if (res.statusCode === 204) resolve();
      else reject(Error('No update'));
    });
    req.setTimeout(1500, () => req.destroy(Error('Timeout')));
    req.once('error', reject);
    req.end(JSON.stringify(data));
  });
  console.log(Object.entries(data.rate_limits).map(([key, row]) =>
    `${key === 'five_hour' ? '5H' : '7D'} ${Math.round(100 - row.used_percentage)}% left`).join(' | '));
}

async function main() {
  const config = await jsonInput(process.stdin, 2 * 1024 * 1024);
  if (typeof config.status === 'string') return sendClaude(config);
  const server = serve(config);
  server.on('error', () => { console.error('Cannot bind. Check the LAN address and port.'); process.exitCode = 1; });
  server.listen(8767, config.address, () => console.log('YUNO QUOTA online. Press Ctrl+C to stop.'));
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main().catch(() => {
    console.error('No reading. Check the connection and active quota windows.');
    process.exitCode = 1;
  });
}
