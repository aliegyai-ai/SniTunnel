#!/usr/bin/env bash
# Multiplex port 443 by SNI using nginx stream (ssl_preread):
#   SNI == <domain>  -> Caddy  (127.0.0.1:8443)  -> websocat -> sshd   (WebSocket/CDN mode)
#   anything else    -> stunnel (127.0.0.1:4443) -> sshd               (direct SNI mode)
# Usage: bash setup-sni-mux.sh vpn.snitunnel.site
DOMAIN="${1:?usage: $0 <domain>}"
mkdir -p /root/stunnel-backup && cp -a /etc/stunnel/. /root/stunnel-backup/
CONFS=$(grep -lE '^\s*accept\s*=\s*(0\.0\.0\.0:)?443\s*$' /etc/stunnel/*.conf)
[ -n "$CONFS" ] || { echo "no accept=443 in /etc/stunnel/*.conf (already moved?)"; grep -n accept /etc/stunnel/*.conf; exit 1; }
apt-get install -y nginx libnginx-mod-stream >/dev/null
systemctl stop nginx 2>/dev/null
rm -f /etc/nginx/sites-enabled/default            # default http site would bind :80 (Caddy owns it)
sed -i -E '/^\s*include\s+\/etc\/nginx\/(sites-enabled|conf\.d)\//s/^/#/' /etc/nginx/nginx.conf
cat > /etc/nginx/snitunnel-stream.conf <<CFG
stream {
    map \$ssl_preread_server_name \$backend {
        ${DOMAIN} 127.0.0.1:8443;
        default   127.0.0.1:4443;
    }
    server {
        listen 443;
        ssl_preread on;
        proxy_pass \$backend;
        proxy_connect_timeout 8s;
    }
}
CFG
grep -q snitunnel-stream /etc/nginx/nginx.conf || echo 'include /etc/nginx/snitunnel-stream.conf;' >> /etc/nginx/nginx.conf
nginx -t || exit 1
systemctl stop stunnel4 stunnel-ssh 2>/dev/null
pkill -x stunnel4 2>/dev/null; sleep 1                 # a stray old stunnel kept :443 once
for CONF in $CONFS; do sed -i -E 's/^(\s*accept\s*=\s*).*443\s*$/\1127.0.0.1:4443/' "$CONF"; done
systemctl start stunnel4 2>/dev/null; systemctl start stunnel-ssh 2>/dev/null
systemctl enable --now nginx && systemctl restart nginx
ufw allow 443/tcp >/dev/null 2>&1
ss -ltnp | grep -E ':(443|4443|8443)\b'
