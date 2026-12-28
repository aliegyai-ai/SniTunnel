# native/masque-server

RDE Phase 4 — سيرفر QUIC/MASQUE لـSniTunnel (يشتغل على Contabo، Linux x86_64).

## الفكرة

فودافون DPI تعدّي **QUIC الحقيقي** فقط على UDP 443 (ولذلك Hysteria2 شغّال)، وتدرِپ أي
UDP غير شبيه بـQUIC (udpcamo XOR فشل على كل البورتات). الحل: سيرفرنا يتكلّم QUIC حقيقي
بـALPN=h3، ويقبل أي SNI، فالـclient يبعت SNI مموّه (www.google.com) والـDPI يراه QUIC عادي.

## الحالة

- **المرحلة 1 (handshake + probe):** ✅ يكمّل TLS 1.3 handshake، يرد `PONG` على bidi stream،
  echo للـdatagrams. يثبت أن QUIC الحقيقي بـSNI مموّه يعدّي الشبكة.
- **المرحلة 2 (CONNECT-UDP relay):** ⏳ لم تُنفَّذ بعد (HTTP/3 CONNECT-UDP، RFC 9298).

## التشغيل

```bash
# شهادة ذاتية (للتمويه + insecure على التطبيق)
masque-server --port 443 --self-signed snitunnel.site

# شهادة Let's Encrypt حقيقية
masque-server --port 443 \
  --cert /etc/letsencrypt/live/snitunnel.site/fullchain.pem \
  --key  /etc/letsencrypt/live/snitunnel.site/privkey.pem
```

التركيب على الخادم: `server/masque-server-install.sh`.

## ECH

rustls يدعم ECH client-side فقط (لا server acceptor حتى الآن). ECH حقيقي مؤجَّل.
