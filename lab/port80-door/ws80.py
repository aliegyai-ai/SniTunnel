# نفس شكل ws80 على خادم علي (اللي نعرفه منه): accept في الحلقة الرئيسية، خيطين و2 ملف لكل اتصال
import socket, threading, xhroute
R = {b'/vless': 10001}
def pipe(a, b):
    try:
        while True:
            d = a.recv(65536)
            if not d: break
            b.sendall(d)
    except Exception: pass
    for s in (a, b):
        try: s.shutdown(2)
        except Exception: pass
def handle(c):
    u = None
    try:
        buf = c.recv(65536); path = xhroute._path(buf)
        if path.startswith(b'/xh'): return xhroute.xh_session(c, buf)
        u = socket.create_connection(('127.0.0.1', 10001 if path.startswith(b'/vless') else 10022)); u.sendall(buf)
        threading.Thread(target=pipe, args=(u, c), daemon=True).start(); pipe(c, u)
    except Exception: pass
    finally:
        c.close()
        if u: u.close()
s = socket.socket(); s.setsockopt(1, 2, 1); s.bind(('0.0.0.0', 80)); s.listen(512)
while True:
    c, _ = s.accept(); threading.Thread(target=handle, args=(c,), daemon=True).start()
