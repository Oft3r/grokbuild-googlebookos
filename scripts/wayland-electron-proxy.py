#!/usr/bin/env python3
"""Transparent Wayland proxy for Electron apps on GooglebookOS (sommelier / ANDROID-WL-1).

Problem:
  ANDROID-WL-1 does not advertise zxdg_decoration_manager_v1 and does not offset pointer
  coordinates by non-zero xdg_surface::set_window_geometry(x, y) CSD shadow insets.
  Frameless Electron windows (VS Code, Grok Build / Cursor) therefore render a (16, 10, 16, 32)
  invisible drop-shadow border, shifting every mouse click away from the visible UI elements.

Fix:
  - Client -> Server (c2s): forwarded 100% verbatim (bytes + SCM_RIGHTS fds), snooped read-only
    to track xdg_toplevel object IDs.
  - Server -> Client (s2c): injects XDG_TOPLEVEL_STATE_MAXIMIZED (1) into xdg_toplevel::configure
    states so Electron drops its CSD shadow & resize margins and emits set_window_geometry(0, 0, W, H).
"""

import array
import collections
import errno
import os
import selectors
import signal
import socket
import struct
import sys

RUNTIME_DIR = os.environ.get("XDG_RUNTIME_DIR", f"/run/user/{os.getuid()}")
UPSTREAM_NAME = os.environ.get("WAYLAND_ELECTRON_UPSTREAM", "wayland-proxy-0")
LISTEN_NAME = os.environ.get("WAYLAND_ELECTRON_LISTEN", "wayland-electron-0")
UPSTREAM_PATH = os.path.join(RUNTIME_DIR, UPSTREAM_NAME)
LISTEN_PATH = os.path.join(RUNTIME_DIR, LISTEN_NAME)

XDG_TOPLEVEL_STATE_MAXIMIZED = 1
MAX_FDS = 256
FD_SIZE = array.array("i").itemsize
CMSG_LEN = socket.CMSG_SPACE(MAX_FDS * FD_SIZE)


def close_fds(fds):
    for fd in fds:
        try:
            os.close(fd)
        except OSError:
            pass


def recv_with_fds(sock):
    fds = array.array("i")
    data, ancdata, _flags, _addr = sock.recvmsg(65536, CMSG_LEN)
    for lvl, typ, cdata in ancdata:
        if lvl == socket.SOL_SOCKET and typ == socket.SCM_RIGHTS:
            usable = len(cdata) - (len(cdata) % FD_SIZE)
            if usable > 0:
                fds.frombytes(cdata[:usable])
    return data, list(fds)


class ProxySession:
    def __init__(self, sel, client_sock):
        self.sel = sel
        self.c = client_sock
        self.c.setblocking(False)
        self.s = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
        self.s.connect(UPSTREAM_PATH)
        self.s.setblocking(False)

        self.c_snoop_buf = bytearray()
        self.s_parse_buf = bytearray()
        self.s_pending_fds = []

        # Outgoing queues: deque of [bytes_or_memoryview, list_of_fds]
        self.c_out = collections.deque()
        self.s_out = collections.deque()

        # Wayland object ID -> interface name
        self.objs = {1: "wl_display"}
        self.closed = False

        self.sel.register(self.c, selectors.EVENT_READ, (self, "c"))
        self.sel.register(self.s, selectors.EVENT_READ, (self, "s"))

    def _update_interest(self, sock, tag, queue):
        if self.closed:
            return
        events = selectors.EVENT_READ | (selectors.EVENT_WRITE if queue else 0)
        try:
            self.sel.modify(sock, events, (self, tag))
        except (KeyError, ValueError, OSError):
            pass

    def _enqueue(self, target_tag, data, fds):
        if not data and not fds:
            return
        if target_tag == "s":
            self.s_out.append([data, fds])
            self._update_interest(self.s, "s", self.s_out)
        else:
            self.c_out.append([data, fds])
            self._update_interest(self.c, "c", self.c_out)

    def flush(self, tag):
        sock = self.c if tag == "c" else self.s
        queue = self.c_out if tag == "c" else self.s_out
        while queue:
            item = queue[0]
            data, fds = item[0], item[1]
            try:
                if fds:
                    anc = [(socket.SOL_SOCKET, socket.SCM_RIGHTS, array.array("i", fds))]
                    sent = sock.sendmsg([data], anc)
                else:
                    sent = sock.send(data)
            except BlockingIOError:
                break
            except OSError as e:
                if e.errno in (errno.EAGAIN, errno.EWOULDBLOCK):
                    break
                self.close()
                return False

            if sent == 0:
                self.close()
                return False

            # Kernel transferred ancdata FDs as soon as sendmsg returned > 0
            if fds:
                close_fds(fds)
                item[1] = []

            if sent < len(data):
                item[0] = data[sent:]
            else:
                queue.popleft()

        self._update_interest(sock, tag, queue)
        return True

    def _snoop_c2s(self, data):
        self.c_snoop_buf.extend(data)
        buf = self.c_snoop_buf
        pos = 0
        n = len(buf)
        while n - pos >= 8:
            oid, op, sz = struct.unpack_from("<IHH", buf, pos)
            if sz < 8 or n - pos < sz:
                break
            pl_start = pos + 8
            pl_len = sz - 8
            iface = self.objs.get(oid)
            if iface == "wl_display" and op == 1 and pl_len >= 4:
                (new_id,) = struct.unpack_from("<I", buf, pl_start)
                self.objs[new_id] = "wl_registry"
            elif iface == "wl_registry" and op == 0 and pl_len >= 12:
                _name, slen = struct.unpack_from("<II", buf, pl_start)
                if 1 <= slen <= pl_len - 8:
                    if_str = bytes(buf[pl_start + 8 : pl_start + 8 + slen - 1]).decode("utf-8", "replace")
                    padded = (slen + 3) & ~3
                    if pl_len >= 8 + padded + 8:
                        _ver, new_id = struct.unpack_from("<II", buf, pl_start + 8 + padded)
                        self.objs[new_id] = if_str
            elif iface == "xdg_wm_base" and op == 2 and pl_len >= 8:
                (new_id,) = struct.unpack_from("<I", buf, pl_start)
                self.objs[new_id] = "xdg_surface"
            elif iface == "xdg_surface" and op == 1 and pl_len >= 4:
                (new_id,) = struct.unpack_from("<I", buf, pl_start)
                self.objs[new_id] = "xdg_toplevel"
            elif iface in ("xdg_surface", "xdg_toplevel") and op == 0:
                self.objs.pop(oid, None)
            pos += sz
        if pos:
            del buf[:pos]

    def on_client_read(self):
        try:
            data, fds = recv_with_fds(self.c)
        except BlockingIOError:
            return
        except OSError:
            self.close()
            return
        if not data and not fds:
            self.close()
            return
        if data:
            self._snoop_c2s(data)
        self._enqueue("s", data, fds)
        self.flush("s")

    def on_server_read(self):
        try:
            data, fds = recv_with_fds(self.s)
        except BlockingIOError:
            return
        except OSError:
            self.close()
            return
        if not data and not fds:
            self.close()
            return
        if fds:
            self.s_pending_fds.extend(fds)
        self.s_parse_buf.extend(data)

        buf = self.s_parse_buf
        pos = 0
        n = len(buf)
        out = bytearray()
        while n - pos >= 8:
            oid, op, sz = struct.unpack_from("<IHH", buf, pos)
            if sz < 8 or n - pos < sz:
                break
            pl_start = pos + 8
            pl_len = sz - 8
            iface = self.objs.get(oid)
            if iface == "wl_display" and op == 1 and pl_len >= 4:
                (del_id,) = struct.unpack_from("<I", buf, pl_start)
                self.objs.pop(del_id, None)
                out.extend(buf[pos : pos + sz])
            elif iface == "xdg_toplevel" and op == 0 and pl_len >= 12:
                w, h, arr_len = struct.unpack_from("<iiI", buf, pl_start)
                if pl_len >= 12 + arr_len and (arr_len % 4 == 0):
                    states = list(struct.unpack_from(f"<{arr_len // 4}I", buf, pl_start + 12)) if arr_len else []
                    if XDG_TOPLEVEL_STATE_MAXIMIZED not in states:
                        states.append(XDG_TOPLEVEL_STATE_MAXIMIZED)
                    new_arr = struct.pack(f"<{len(states)}I", *states)
                    new_pl = struct.pack("<iiI", w, h, len(new_arr)) + new_arr
                    out.extend(struct.pack("<IHH", oid, op, 8 + len(new_pl)))
                    out.extend(new_pl)
                else:
                    out.extend(buf[pos : pos + sz])
            else:
                out.extend(buf[pos : pos + sz])
            pos += sz

        if pos:
            del buf[:pos]

        if out:
            send_fds = self.s_pending_fds
            self.s_pending_fds = []
            self._enqueue("c", bytes(out), send_fds)
            self.flush("c")

    def close(self):
        if self.closed:
            return
        self.closed = True
        close_fds(self.s_pending_fds)
        self.s_pending_fds = []
        for q in (self.c_out, self.s_out):
            while q:
                _, fds = q.popleft()
                close_fds(fds)
        for sk in (self.c, self.s):
            try:
                self.sel.unregister(sk)
            except (KeyError, ValueError):
                pass
            try:
                sk.close()
            except OSError:
                pass


def main():
    try:
        os.unlink(LISTEN_PATH)
    except FileNotFoundError:
        pass

    srv = socket.socket(socket.AF_UNIX, socket.SOCK_STREAM)
    srv.bind(LISTEN_PATH)
    os.chmod(LISTEN_PATH, 0o600)
    srv.listen(32)
    srv.setblocking(False)

    sel = selectors.DefaultSelector()
    sel.register(srv, selectors.EVENT_READ, (None, "accept"))

    running = True

    def handle_sig(_sig, _frame):
        nonlocal running
        running = False

    signal.signal(signal.SIGTERM, handle_sig)
    signal.signal(signal.SIGINT, handle_sig)

    try:
        while running:
            for key, mask in sel.select(timeout=1.0):
                sess, tag = key.data
                if tag == "accept":
                    try:
                        c_sock, _ = srv.accept()
                    except OSError:
                        continue
                    try:
                        ProxySession(sel, c_sock)
                    except OSError as e:
                        print(f"[wayland-electron-proxy] upstream connect failed: {e}", file=sys.stderr, flush=True)
                        try:
                            c_sock.close()
                        except OSError:
                            pass
                elif not sess.closed:
                    if mask & selectors.EVENT_READ:
                        if tag == "c":
                            sess.on_client_read()
                        else:
                            sess.on_server_read()
                    if not sess.closed and (mask & selectors.EVENT_WRITE):
                        sess.flush(tag)
    finally:
        sel.close()
        srv.close()
        try:
            os.unlink(LISTEN_PATH)
        except FileNotFoundError:
            pass


if __name__ == "__main__":
    main()
