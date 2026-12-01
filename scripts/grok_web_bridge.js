#!/usr/bin/env node
/**
 * Grok Build Local Security & Deep-Link Gateway (:18086 -> websockify 127.0.0.1:18087)
 *
 * 1. Enforces strict WebSocket Origin validation (blocks Cross-Site WebSocket Hijacking / CSWSH
 *    from external websites visited in Android's browser).
 * 2. Exposes POST /api/open-url (non-browser callers only, strict cursor:// or grok-build://
 *    scheme validation) so Android OAuth callbacks (e.g. MCP server OAuth) route straight into
 *    Grok Build running on DISPLAY=:1.
 * 3. Transparently proxies noVNC HTTP assets and allowed WebSockets to 127.0.0.1:18087.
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

function isValidDeepLink(raw) {
  if (typeof raw !== 'string' || raw.length === 0 || raw.length > 8192) {
    return false;
  }
  if (/[\x00-\x1f\x7f]/.test(raw)) {
    return false;
  }
  return raw.startsWith('cursor://') || raw.startsWith('grok-build://');
}

function dispatchOpenUrl(targetUrl) {
  const env = Object.assign({}, process.env, {
    HOME: USER_HOME,
    DISPLAY: ':1',
    XDG_RUNTIME_DIR: RUNTIME_DIR,
    DBUS_SESSION_BUS_ADDRESS: `unix:path=${RUNTIME_DIR}/bus`,
    ELECTRON_OZONE_PLATFORM_HINT: 'x11',
    GTK_THEME: 'Adwaita:dark',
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

function sendJson(res, status, obj) {
  const body = JSON.stringify(obj);
  res.writeHead(status, {
    'Content-Type': 'application/json; charset=utf-8',
    'Content-Length': Buffer.byteLength(body),
    'Cache-Control': 'no-store',
  });
  res.end(body);
}

const server = http.createServer((req, res) => {
  const urlPath = (req.url || '/').split('?')[0];

  if (req.method === 'POST' && urlPath === '/api/open-url') {
    // Reject cross-origin browser requests (Android HttpURLConnection sends no Origin header)
    if (req.headers.origin) {
      return sendJson(res, 403, { ok: false, error: 'Cross-origin requests are forbidden' });
    }
    let body = '';
    req.setEncoding('utf8');
    req.on('data', (chunk) => {
      body += chunk;
      if (body.length > 16384) {
        req.destroy();
      }
    });
    req.on('end', () => {
      try {
        const parsed = JSON.parse(body || '{}');
        if (!isValidDeepLink(parsed.url)) {
          return sendJson(res, 400, { ok: false, error: 'Only cursor:// or grok-build:// URLs are allowed' });
        }
        dispatchOpenUrl(parsed.url);
        return sendJson(res, 200, { ok: true, dispatched: true });
      } catch (_) {
        return sendJson(res, 400, { ok: false, error: 'Invalid JSON payload' });
      }
    });
    return;
  }

  // Proxy all other HTTP requests to local websockify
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

  upstreamSocket.on('error', () => {
    clientSocket.destroy();
  });
  clientSocket.on('error', () => {
    upstreamSocket.destroy();
  });
});

server.listen(LISTEN_PORT, LISTEN_HOST, () => {
  console.log(`[grok-web-bridge] Listening on http://${LISTEN_HOST}:${LISTEN_PORT} -> ${UPSTREAM_HOST}:${UPSTREAM_PORT}`);
});
