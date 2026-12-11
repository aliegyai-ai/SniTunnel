# XHTTP router for ws80.py — يتحط جنبه في /opt/ws80/xhroute.py
#
# ليه مش pipe عادي زي /vless؟
#   Cloudflare بيعيد استخدام نفس الاتصال بالسيرفر لطلبات كتير (keep-alive). WebSocket بيقفل
#   الاتصال على نفسه فمفيش مشكلة، لكن XHTTP طلبات HTTP عادية. لو عملنا pipe للاتصال كله لـ Xray،
#   أي طلب /vless ييجي بعده على نفس الاتصال هيروح غلط. فهنا بنمرر طلب /xh واحد في المرة،
#   وأول طلب مش /xh بنرجّع الاتصال كله لـ ws80 نفسه (127.0.0.1:80) يوزّعه زي العادي.
import socket
import threading

XH_PREFIX = b'/xh'
XH_BACKEND = ('127.0.0.1', 10880)
SELF = ('127.0.0.1', 80)


def _read_head(c, buf):
    while b'\r\n\r\n' not in buf:
        d = c.recv(65536)
        if not d:
            return None, buf
        buf += d
        if len(buf) > 65536:
            return None, buf
    i = buf.index(b'\r\n\r\n') + 4
    return buf[:i], buf[i:]


def _path(head):
    parts = head.split(b'\r\n', 1)[0].split(b' ')
    return parts[1] if len(parts) > 1 else b'/'


def _header(head, name):
    for line in head.split(b'\r\n')[1:]:
        k, _, v = line.partition(b':')
        if k.strip().lower() == name:
            return v.strip()
    return None


def _pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d:
                break
            b.sendall(d)
    except Exception:
        pass
    for s in (a, b):
        try:
            s.shutdown(socket.SHUT_RDWR)
        except Exception:
            pass


def _handoff(c, data, addr):
    """يسلّم باقي الاتصال كما هو (pipe في الاتجاهين)"""
    u = socket.create_connection(addr)
    u.sendall(data)
    threading.Thread(target=_pipe, args=(u, c), daemon=True).start()
    _pipe(c, u)
    u.close()


def xh_session(c, buf):
    """buf = كل اللي اتقرا من الاتصال لحد دلوقتي (أوله طلب /xh)"""
    while True:
        head, rest = _read_head(c, buf)
        if head is None:
            return
        if not _path(head).startswith(XH_PREFIX):
            return _handoff(c, head + rest, SELF)
        te = (_header(head, b'transfer-encoding') or b'').lower()
        upgrade = _header(head, b'upgrade')
        if b'chunked' in te or upgrade:
            # رفع متواصل (stream-up) أو upgrade: الاتصال كله لـ Xray
            return _handoff(c, head + rest, XH_BACKEND)
        n = int(_header(head, b'content-length') or b'0')
        while len(rest) < n:
            d = c.recv(65536)
            if not d:
                return
            rest += d
        body, buf = rest[:n], rest[n:]
        # طلب واحد لـ Xray على اتصال جديد بـ Connection: close، والرد يرجع كله
        lines = [l for l in head[:-4].split(b'\r\n') if not l.lower().startswith(b'connection:')]
        req = b'\r\n'.join(lines) + b'\r\nConnection: close\r\n\r\n' + body
        u = socket.create_connection(XH_BACKEND)
        try:
            u.sendall(req)
            resp_head, resp_rest = _read_head(u, b'')
            if resp_head is None:
                return
            # نشيل Connection: close من الرد عشان Cloudflare يكمّل يستخدم الاتصال
            rl = [l for l in resp_head[:-4].split(b'\r\n') if not l.lower().startswith(b'connection:')]
            framed = _header(resp_head, b'content-length') is not None or \
                b'chunked' in (_header(resp_head, b'transfer-encoding') or b'').lower()
            if not framed:
                rl.append(b'Connection: close')
            c.sendall(b'\r\n'.join(rl) + b'\r\n\r\n' + resp_rest)
            while True:
                d = u.recv(65536)
                if not d:
                    break
                c.sendall(d)
        finally:
            u.close()
        if not framed:
            return
