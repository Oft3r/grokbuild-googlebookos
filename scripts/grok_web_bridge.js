#!/usr/bin/env node
/**
 * Grok Build Local Security, Outbound Browser & Deep-Link Gateway (:18086 -> websockify 127.0.0.1:18087)
 *
 * 1. Enforces strict WebSocket Origin validation (blocks Cross-Site WebSocket Hijacking / CSWSH).
 * 2. Exposes POST /api/open-url (non-browser callers only, cursor:// & grok-build:// only)
 *    to deliver Android Chrome OAuth callbacks back into Grok Build on DISPLAY=:1.
 * 3. Exposes GET /api/events (same-origin SSE stream to the foreground Android WebView) and
 *    POST /api/host-open-url (loopback-only, http/https only) so clicking links inside Grok Build
 *    (Connect Slack, Connect GitHub, MCP OAuth, docs) opens Android Chrome from the foreground APK,
 *    bypassing Android 16 background activity launch restrictions on Terminal's url_forwarder.
 */
'use strict';

const http = require('http');
const net = require('net');
const { spawn } = require('child_process');

const LISTEN_HOST = process.env.GROK_BRIDGE_HOST || '0.0.0.0';
const LISTEN_PORT = parseInt(process.env.GROK_BRIDGE_PORT || '18086', 10);
const UPSTREAM_HOST = '127.0.0.1';
const UPSTREAM_PORT = parseInt(process.env.GROK_NOVNC_PORT || '18087', 10);
const USER_HOME = process.env.HOME || '/home/droid';
const RUNTIME_DIR = process.env.XDG_RUNTIME_DIR || `/run/user/${process.getuid()}`;

const ALLOWED_ORIGINS = new Set([
  `http://localhost:${LISTEN_PORT}`,
  `http://127.0.0.1:${LISTEN_PORT}`,
]);

const sseClients = new Set();

function isValidDeepLink(raw) {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 8192) return false;
  if (/[\x00-\x1f\x7f]/.test(raw)) return false;
  return raw.startsWith('cursor://') || raw.startsWith('grok-build://');
}

function isValidHttpUrl(raw) {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 8192) return false;
  if (/[\x00-\x1f\x7f]/.test(raw)) return false;
  return raw.startsWith('http://') || raw.startsWith('https://');
}

function isLoopbackAddr(addr) {
  return addr === '127.0.0.1' || addr === '::1' || addr === '::ffff:127.0.0.1';
}

function dispatchOpenUrl(targetUrl) {
  const env = Object.assign({}, process.env, {
    HOME: USER_HOME,
    DISPLAY: ':1',
    XDG_RUNTIME_DIR: RUNTIME_DIR,
    DBUS_SESSION_BUS_ADDRESS: `unix:path=${RUNTIME_DIR}/bus`,
    ELECTRON_OZONE_PLATFORM_HINT: 'x11',
    GTK_THEME: 'Adwaita:dark',
    PATH: `/usr/local/lib/grok-bin:${process.env.PATH || '/usr/local/bin:/usr/bin:/bin'}`,
    BROWSER: '/usr/local/lib/grok-bin/xdg-open',
  });
  delete env.WAYLAND_DISPLAY;

  const child = spawn(
    '/usr/share/cursor/cursor',
    ['--ozone-platform=x11', '--disable-gpu', '--open-url', targetUrl],
    {
      cwd: USER_HOME,
      env,
      detached: true,
      stdio: 'ignore',
    }
  );
  child.unref();
}

function broadcastHostOpenUrl(url) {
  const frame = `event: open-url\ndata: ${JSON.stringify({ url })}\n\n`;
  let delivered = 0;
  for (const res of sseClients) {
    try {
      res.write(frame);
      delivered++;
    } catch (_) {
      sseClients.delete(res);
    }
  }
  return delivered > 0;
}

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

function readJsonBody(req, maxBytes, cb) {
  let body = '';
  let aborted = false;
  req.setEncoding('utf8');
  req.on('data', (chunk) => {
    body += chunk;
    if (body.length > maxBytes) {
      aborted = true;
      req.destroy();
    }
  });
  req.on('end', () => {
    if (aborted) return;
    try {
      cb(null, JSON.parse(body || '{}'));
    } catch (e) {
      cb(e, null);
    }
  });
}

const server = http.createServer((req, res) => {
  const urlPath = (req.url || '/').split('?')[0];

  // SSE stream consumed only by same-origin WebView client to trigger foreground browser intents
  if (req.method === 'GET' && urlPath === '/api/events') {
    if (req.headers.origin && !ALLOWED_ORIGINS.has(req.headers.origin)) {
      return sendJson(res, 403, { ok: false, error: 'Forbidden origin' });
    }
    res.writeHead(200, {
      'Content-Type': 'text/event-stream; charset=utf-8',
      'Cache-Control': 'no-cache, no-store',
      Connection: 'keep-alive',
    });
    res.write(': connected\n\n');
    sseClients.add(res);
    const keepalive = setInterval(() => {
      try {
        res.write(': ping\n\n');
      } catch (_) {
        clearInterval(keepalive);
        sseClients.delete(res);
      }
    }, 25000);
    req.on('close', () => {
      clearInterval(keepalive);
      sseClients.delete(res);
    });
    return;
  }

  // Called by VM's /usr/local/lib/grok-bin/xdg-open to open an http(s) URL in Android Chrome
  if (req.method === 'POST' && urlPath === '/api/host-open-url') {
    if (!isLoopbackAddr(req.socket.remoteAddress) || req.headers.origin) {
      return sendJson(res, 403, { ok: false, error: 'Loopback non-browser requests only' });
    }
    readJsonBody(req, 16384, (err, parsed) => {
      if (err || !parsed || !isValidHttpUrl(parsed.url)) {
        return sendJson(res, 400, { ok: false, error: 'Only http:// or https:// URLs are allowed' });
      }
      const delivered = broadcastHostOpenUrl(parsed.url);
      return sendJson(res, 200, { ok: true, delivered });
    });
    return;
  }

  // Called by Android APK to forward cursor:// or grok-build:// OAuth callbacks into Grok Build
  if (req.method === 'POST' && urlPath === '/api/open-url') {
    if (req.headers.origin) {
      return sendJson(res, 403, { ok: false, error: 'Cross-origin requests are forbidden' });
    }
    readJsonBody(req, 16384, (err, parsed) => {
      if (err || !parsed || !isValidDeepLink(parsed.url)) {
        return sendJson(res, 400, { ok: false, error: 'Only cursor:// or grok-build:// URLs are allowed' });
      }
      dispatchOpenUrl(parsed.url);
      return sendJson(res, 200, { ok: true, dispatched: true });
    });
    return;
  }

  // Proxy all other HTTP requests to internal websockify
  const proxyReq = http.request(
    {
      hostname: UPSTREAM_HOST,
      port: UPSTREAM_PORT,
      path: req.url,
      method: req.method,
      headers: req.headers,
    },
    (proxyRes) => {
      res.writeHead(proxyRes.statusCode || 502, proxyRes.headers);
      proxyRes.pipe(res);
    }
  );
  proxyReq.on('error', () => {
    if (!res.headersSent) {
      res.writeHead(502, { 'Content-Type': 'text/plain' });
    }
    res.end('Upstream noVNC unavailable');
  });
  req.pipe(proxyReq);
});

server.on('upgrade', (req, clientSocket, head) => {
  const origin = req.headers.origin || '';
  if (!ALLOWED_ORIGINS.has(origin)) {
    clientSocket.write(
      'HTTP/1.1 403 Forbidden\r\nContent-Type: text/plain\r\nConnection: close\r\n\r\nForbidden WebSocket Origin\r\n'
    );
    clientSocket.destroy();
    return;
  }

  const upstreamSocket = net.connect(UPSTREAM_PORT, UPSTREAM_HOST, () => {
    let rawReq = `${req.method} ${req.url} HTTP/${req.httpVersion}\r\n`;
    for (let i = 0; i < req.rawHeaders.length; i += 2) {
      rawReq += `${req.rawHeaders[i]}: ${req.rawHeaders[i + 1]}\r\n`;
    }
    rawReq += '\r\n';
    upstreamSocket.write(rawReq);
    if (head && head.length > 0) {
      upstreamSocket.write(head);
    }
    upstreamSocket.pipe(clientSocket);
    clientSocket.pipe(upstreamSocket);
  });

  upstreamSocket.on('error', () => clientSocket.destroy());
  clientSocket.on('error', () => upstreamSocket.destroy());
});

server.listen(LISTEN_PORT, LISTEN_HOST, () => {
  console.log(`[grok-web-bridge] Listening on http://${LISTEN_HOST}:${LISTEN_PORT} -> ${UPSTREAM_HOST}:${UPSTREAM_PORT}`);
});
