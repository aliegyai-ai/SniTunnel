import http.server,urllib.parse
class H(http.server.BaseHTTPRequestHandler):
    protocol_version="HTTP/1.1"
    def do_GET(s):
        n=int(urllib.parse.parse_qs(urllib.parse.urlparse(s.path).query).get("n",["0"])[0])
        s.send_response(200); s.send_header("Content-Length",str(n)); s.end_headers()
        try:
            while n>0: k=min(n,65536); s.wfile.write(b"\0"*k); n-=k
        except OSError: pass
    def log_message(s,*a): pass
http.server.ThreadingHTTPServer(("198.18.50.1",8010),H).serve_forever()
