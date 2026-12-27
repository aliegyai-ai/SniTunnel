# update-channel

أدوات توقيع + نشر الـEndpointEnvelope لـRendezvous Mesh (RDE Phase 4.5).

## الملفات

- `generate-key.sh` — توليد Ed25519 keypair مرة واحدة. الـprivate key محلي عندك فقط.
- `build-envelope.py` — بناء envelope بتنسيق JSON من endpoints حقيقية + توقيع.
- `publish-gist.sh` — نشر الـenvelope على GitHub Gist كـraw source لـGithubGistSource.
- `publish-doh.sh` — نشر base64(envelope) كـTXT record عبر Cloudflare API.

## الـworkflow الكامل (مرة واحدة أول مرة)

```bash
# 1) توليد مفتاح (مرة واحدة)
bash update-channel/generate-key.sh
# → update-channel/.keys/rde-rendezvous.key (sec)
# → update-channel/.keys/rde-rendezvous.pub.hex (64 hex chars)

# 2) تحديث TrustedKey في الـAPK
hex=$(cat update-channel/.keys/rde-rendezvous.pub.hex)
sed -i "s/PUBKEY_HEX_PLACEHOLDER = \"[^\"]*\"/PUBKEY_HEX_PLACEHOLDER = \"$hex\"/" \
    app/src/main/java/com/redteam/snitunnel/rde/rendezvous/RendezvousMesh.kt

# 3) commit + push (فيه أول build يحمل الـpub key)
git add app/src/main/java/com/redteam/snitunnel/rde/rendezvous/RendezvousMesh.kt
git commit -m "rde: TrustedKey للـRendezvous"
git push
```

## نشر envelope (كل مرة تحب تحدّث الـendpoints)

```bash
# 1) ابنِ envelope (مش بتحط IP هنا — بتحط السطور بطريقة آمنة)
python3 update-channel/build-envelope.py \
    --output update-channel/current.json \
    --sec update-channel/.keys/rde-rendezvous.key \
    --ttl-hours 168

# 2) انشر على gist
bash update-channel/publish-gist.sh update-channel/current.json
# أو/و على DoH TXT (لو عندك DNS على Cloudflare)
bash update-channel/publish-doh.sh update-channel/current.json
```

## الأمان

- **الـprivate key لا يُنشر أبداً.** الـ`.keys/` في `.gitignore`.
- **Rotation للمفتاح** = release جديد للـAPK بـTrustedKey جديد.
- **Envelopes لها TTL** (`expires_at_ms`) — الـapp بيرفض اللي expired.
- **الـendpoints نفسها** ممكن تكون سرية — بس لو حد اعترض الـgist، هيعرف الـIPs.
  الحل: نشر على عدة مصادر بحيث الأعداء ما يقدروش يمسكوا الكل.
