"""موقع المعمل: ‏/ok = رد فاضي (فحص الطرق)، و/z/<بايت> = تنزيل بالحجم ده."""
import socket, threading
Z = bytes(65536)


def serve(c):
    try:
        f = c.makefile("rb")
        while True:
            l = f.readline().split()
            if len(l) < 2: return
            while f.readline() not in (b"\r\n", b"\n", b""): pass
            n = int(l[1].split(b"/z/")[1].split(b"?")[0]) if b"/z/" in l[1] else 0
            c.sendall(b"HTTP/1.1 %s\r\nContent-Length: %d\r\n\r\n" % (b"200 OK" if n else b"204 No Content", n))
            while n > 0: k = min(n, 65536); c.sendall(Z[:k]); n -= k
    except (OSError, ValueError, IndexError): pass
    finally: c.close()


s = socket.create_server(("0.0.0.0", 8000), backlog=512)
while True: threading.Thread(target=serve, args=(s.accept()[0],), daemon=True).start()
