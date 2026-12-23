import { strict as assert } from 'node:assert';
import { once } from 'node:events';
import { X509Certificate } from 'node:crypto';
import { request } from 'node:https';
import { serve } from '../../../../tools/quota-bridge.mjs';

let input = '';
for await (const chunk of process.stdin) input += chunk;
const config = JSON.parse(input);
const server = serve(config, async () => ({
  rateLimits: { primary: { usedPercent: 58, windowDurationMins: 300, resetsAt: 4000000000 } },
}));
server.listen(0, '127.0.0.1');
await once(server, 'listening');
const query = (path, token, body) => new Promise((resolve, reject) => {
  const req = request({ host: '127.0.0.1', port: server.address().port, path,
    ca: new X509Certificate(Buffer.from(config.cert, 'base64')).toString(),
    method: body ? 'POST' : 'GET', headers: { Authorization: `Bearer ${token}` } }, async res => {
    let data = '';
    for await (const chunk of res) data += chunk;
    resolve({ status: res.statusCode, data: data && JSON.parse(data) });
  });
  req.on('error', reject);
  req.end(body && JSON.stringify(body));
});
try {
  const status = { rate_limits: { five_hour: { used_percentage: 55, resets_at: 4000000000 } } };
  assert.equal((await query('/v1/codex', config.feed)).status, 401);
  assert.equal((await query('/v1/codex', config.reader)).data.rateLimits.primary.usedPercent, 58);
  assert.equal((await query('/local/claude', config.reader, status)).status, 405);
  assert.equal((await query('/local/claude', config.feed, status)).status, 204);
  assert.deepEqual((await query('/v1/claude', config.reader)).data.rate_limits, status.rate_limits);
  console.log('PASS: local TLS, read/write separation and both quota providers');
} finally {
  server.close();
}
