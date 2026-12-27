# native/masque

RDE Phase 4 — عميل MASQUE (CONNECT-UDP على HTTP/3، RFC 9298) لـSniTunnel.

## الحالة

**Scaffold.** البرنامج بيبني، بيقرا الإعداد من stdin، بيفتح SOCKS5 محلي،
وبيحاول handshake QUIC + ALPN h3 للـproxy. **بس** SOCKS5 بيقفل أي اتصال فوراً،
والـMASQUE CONNECT-UDP request نفسه لسه مش موصّل.

## البناء

```bash
cd native/masque
cargo build --release --target aarch64-linux-android
# الناتج: target/aarch64-linux-android/release/masque
```

في CI (`build.yml`): هيضاف لقايمة المحرّكات ويتنسخ `jniLibs/arm64-v8a/libmasque.so`.

## التشغيل محلياً (للتجربة)

```bash
cat <<EOF | ./target/release/masque
proxy=https://snitunnel.site:443
sni=snitunnel.site
alpn=h3
masque_path=/.well-known/masque/udp/
host=inner.example
socks_port=0
EOF
```

النتيجة JSON على stdout:
```
{"status":"listening","socks_port":54321}
{"status":"connected","rtt_ms":87}
```

## المطلوب لاحقاً (Phase 4 implementation)

1. **H3 CONNECT-UDP request:** إرسال `:method = CONNECT`, `:protocol = connect-udp`,
   `:authority = <sni>`, `:path = <masque_path><inner-host>/`.
2. **Capsule protocol (RFC 9297):** تغليف UDP datagrams في HTTP capsules.
3. **SOCKS5 handshake:** قبول VER=5 + METHODS + REQUEST + CONNECT، forwarding للـMASQUE stream.
4. **UDP datagram forwarding:** QUIC DATAGRAM (RFC 9221) للـperformance.
5. **Server side:** على Contabo، إعداد Caddy بـMASQUE handler (`handle @masque` في Caddyfile).

## المصادر

- RFC 9297 — HTTP Datagrams and the Capsule Protocol
- RFC 9298 — Proxying UDP in HTTP
- RFC 9484 — Proxying IP in HTTP
- Cloudflare blog — "What is MASQUE?"
- Google Chrome implementation — `net/third_party/quiche/src/quiche/quic/core/http/`
