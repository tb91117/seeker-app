/**
 * Local dev server: the same handler as the Vercel function, on plain Node http.
 *
 *   npm run dev                      -> http://127.0.0.1:3300 (the Android emulator reaches it at http://10.0.2.2:3300)
 *   TAILGUARD_PORT=4000 TAILGUARD_HOST=0.0.0.0 npm run dev  -> another port, or listen on the LAN (physical phone)
 *
 * Settings come from the process environment only (COINGECKO_API_KEY, COINGECKO_PLAN,
 * RATE_LIMIT_PER_MINUTE). No .env file is loaded.
 */
import { createServer } from 'node:http';
import { handle } from '../lib/proxy.js';

const port = Number(process.env.TAILGUARD_PORT) || 3300;
const host = process.env.TAILGUARD_HOST || '127.0.0.1';

const server = createServer(async (req, res) => {
  try {
    const headers = new Headers();
    for (const [name, value] of Object.entries(req.headers)) {
      if (value === undefined || name === 'x-forwarded-for' || name === 'x-real-ip') continue;
      headers.set(name, Array.isArray(value) ? value.join(', ') : value);
    }
    // Like Vercel, the server decides the client IP for rate limiting; clients can't set it.
    headers.set('x-real-ip', req.socket.remoteAddress ?? 'unknown');
    const request = new Request(new URL(req.url ?? '/', `http://localhost:${port}`), {
      method: req.method ?? 'GET',
      headers,
    });
    const response = await handle(request, process.env);
    const body = Buffer.from(await response.arrayBuffer());
    res.writeHead(response.status, Object.fromEntries(response.headers));
    res.end(body);
    console.log(`${req.method} ${req.url} -> ${response.status}`);
  } catch {
    res.writeHead(500, { 'content-type': 'application/json; charset=utf-8' });
    res.end(JSON.stringify({ error: 'internal_error', message: 'Unexpected server error.' }));
  }
});

server.listen(port, host, () => {
  const keyConfigured = Boolean(process.env.COINGECKO_API_KEY?.trim());
  console.log(`Tailguard server on http://${host}:${port} (Android emulator: http://10.0.2.2:${port})`);
  console.log(`CoinGecko key configured: ${keyConfigured}${keyConfigured ? '' : ' (keyless public API)'}`);
});
