#!/usr/bin/env python3
"""
2.98: إعدادات Xray للاختبار في CI — نفس الأشكال اللي التطبيق بيكتبها (XrayBridge.buildConfig وXrayHyBridge.configJson).
خطوة «Test Xray configs» في build.yml بتشغّل `xray run -test` على كل ملف بنفس نسخة Xray المثبّتة: لو نسخة جديدة شالت
أو غيّرت حاجة بنستخدمها، البناء يقف قبل ما يوصل للموبايل. لو غيّرت شكل الإعداد في الكود، حدّث هنا.
القيم (UUID، المفاتيح، كلمات السر) بتتولّد عشوائياً وقت التشغيل — مفيش أي قيمة متخزّنة في الريبو (الريبو عام).
الاستخدام: gen_xray_tests.py <مجلد>
"""
import base64
import json
import os
import sys
import uuid

UUID = str(uuid.uuid4())
RELAY, SOCKS = 41000, 1080
DOC_IP = ".".join(["203", "0", "113", "10"])   # نطاق التوثيق (RFC 5737) — مش عنوان حقيقي


def rnd_pass():
    return base64.b64encode(os.urandom(12)).decode()


def socks():
    return {"tag": "socks-in", "listen": "127.0.0.1", "port": SOCKS, "protocol": "socks",
            "settings": {"auth": "noauth", "udp": True, "ip": "127.0.0.1"}}


def stream(net, sec, path="/p", host="example.com", sni="", alpn=None, xmode="auto", svc="grpc", fp="chrome",
           pbk="", sid="", spx="/", frag=False):
    s = {"network": net, "security": sec}
    if net == "ws": s["wsSettings"] = {"path": path, "host": host}
    if net == "httpupgrade": s["httpupgradeSettings"] = {"path": path, "host": host}
    if net == "xhttp": s["xhttpSettings"] = {"path": path, "host": host, "mode": xmode}
    if net == "grpc": s["grpcSettings"] = {"serviceName": svc, "authority": host}
    sn = sni or host
    if sec == "tls":
        t = {"serverName": sn, "fingerprint": fp}
        if alpn: t["alpn"] = alpn
        s["tlsSettings"] = t
    if sec == "reality":
        s["realitySettings"] = {"serverName": sn, "fingerprint": fp, "publicKey": pbk, "shortId": sid, "spiderX": spx}
    if frag: s["sockopt"] = {"dialerProxy": "frag"}
    return s


def out(proto, secret, st, flow="", mux=True, cipher="auto"):
    se = {"address": "127.0.0.1", "port": RELAY}
    if proto == "trojan": se["password"] = secret
    elif proto == "shadowsocks": se.update({"method": "2022-blake3-aes-128-gcm", "password": secret, "uot": True, "UoTVersion": 2})
    elif proto == "vmess": se.update({"id": secret, "security": cipher})
    else:
        se.update({"id": secret, "encryption": "none"})
        if flow: se["flow"] = flow
    o = {"tag": "proxy-" + proto, "protocol": proto, "settings": se, "streamSettings": st}
    if mux: o["mux"] = {"enabled": True, "concurrency": 8}
    return o


def cfg(outs, extra=None, routing=None, observatory=None):
    c = {"log": {"loglevel": "warning"}, "inbounds": [socks()], "outbounds": outs + (extra or [])}
    if routing: c["routing"] = routing
    if observatory: c["observatory"] = observatory
    return c


frag = {"tag": "frag", "protocol": "freedom",
        "settings": {"fragment": {"packets": "tlshello", "length": "100-200", "interval": "10-20"}}}


# 2.99.4: وقت حد الرفع — مخزن استقبال صغير لمدخل SOCKS (SO_RCVBUF=8) + مخزن Xray الداخلي 4 كيلو (افتراضي arm64)
RCVBUF_OPT = {"customSockopt": [{"network": "tcp", "level": "1", "opt": "8", "value": "32768", "type": "int"}]}
SMALL_POLICY = {"levels": {"0": {"bufferSize": 4}}}


def hy(hop, obfs, up, down, pinv, address=DOC_IP, port=443, auth=None, sni="www.youtube.com", socks_port=SOCKS,
       parrot=True, rcvbuf=True, long_idle=True):
    """نفس XrayHyBridge.configJson — 2.98.1: بقى بباراميترات عشان اختبار الاتصال الحقيقي (hy_xray_e2e.py) يستخدمه"""
    tls = {"serverName": sni, "alpn": ["h3"]}
    if pinv: tls["pinnedPeerCertSha256"] = pinv
    st = {"network": "hysteria", "security": "tls", "tlsSettings": tls,
          "hysteriaSettings": {"version": 2, "auth": auth or rnd_pass()}}
    udp = []   # آخر قناع = الأقرب للشبكة (Xray بيعكس القايمة) ← udphop لازم يبقى الأخير
    if obfs: udp.append({"type": "salamander", "settings": {"password": obfs}})
    # 2.99.2: بورت عشوائي مع كل اتصال (perConnRemote) — مفيش تنقّل وسط الاتصال (كان بيقتله على فودافون)
    if hop: udp.append({"type": "udphop", "settings": {"mode": "perConnRemote", "remotePorts": "%d,%s" % (port, hop)}})
    fm = {}
    if udp: fm["udp"] = udp
    # 2.99.1: keepalive زي الأصلي (10/30)، وforce-brutal لو فيه حد رفع (Xray مع brutal بيتجاهل الحد لو الخادم ردّ Rx=0)
    # 2.99.6: 120 (أقصى قيمة) — نوم الهاتف (problems.md #59). 2.99.7: إعداد HyQuic.longIdle مقفول ← 30 (زي Chrome بالظبط)
    q = {"keepAlivePeriod": 10, "maxIdleTimeout": 120 if long_idle else 30}
    if not parrot: q["disableChromeParrot"] = True   # 2.99.2: إعداد «QUIC بشكل Chrome» مقفول
    if up: q.update({"congestion": "force-brutal", "brutalUp": "%d kbps" % max(up, 530)})
    elif down: q["congestion"] = "brutal"
    if down: q["brutalDown"] = "%d kbps" % max(down, 530)
    fm["quicParams"] = q
    st["finalmask"] = fm
    ob = {"tag": "proxy", "protocol": "hysteria", "settings": {"version": 2, "address": address, "port": port},
          "streamSettings": st}
    inb = socks()
    inb["port"] = socks_port
    if up and rcvbuf:   # 2.99.4 (XrayHyBridge): rcvbuf=False بس في اختبار المقارنة «من غير الإصلاح»
        inb["streamSettings"] = {"sockopt": RCVBUF_OPT}
    # 2.98.3: info + access none زي التطبيق (سبب فشل الاتصال بالسيرفر بيتكتب بمستوى Info)
    c = {"log": {"loglevel": "info", "access": "none"}, "inbounds": [inb], "outbounds": [ob]}
    if up and rcvbuf:
        c["policy"] = SMALL_POLICY
    if up or down:   # 2.99.3: وقت الحد QUIC (UDP 443) من التطبيقات ممنوع
        c["outbounds"].append({"tag": "block", "protocol": "blackhole"})
        c["routing"] = {"rules": [{"type": "field", "network": "udp", "port": "443", "outboundTag": "block"}]}
    return c


def xh3(up=0, long_idle=True, parrot=True, address=DOC_IP, port=443, host="example.com", path="/xh", sni="",
        socks_port=SOCKS, pin="", limited=False):
    """2.99.8: نفس XrayBridge في وضع HTTP/3 (XHTTP + alpn h3): المخرج بيروح للعنوان مباشرة (من غير الوسيط)، وQUIC بنفس
    إعدادات Hysteria2 (finalmask.quicParams). وقت حد الرفع: force-brutal + زي باقي Xray (منع QUIC، ومخازن صغيرة)."""
    st = stream("xhttp", "tls", path=path, host=host, sni=sni, alpn=["h3"], xmode="auto")
    if pin:   # اختبار الاتصال الحقيقي بس (شهادة ذاتية) — التطبيق مابيحطّش بصمة (شهادة Cloudflare حقيقية)
        st["tlsSettings"]["pinnedPeerCertSha256"] = pin
    q = {"keepAlivePeriod": 10, "maxIdleTimeout": 120 if long_idle else 30}
    if not parrot:
        q["disableChromeParrot"] = True
    if up:
        q.update({"congestion": "force-brutal", "brutalUp": f"{max(up, 530)} kbps"})
    st["finalmask"] = {"quicParams": q}
    if limited and up:
        st["sockopt"] = {"customSockopt": [{"network": "tcp", "level": "1", "opt": "7", "value": "32768", "type": "int"}]}
    o = out("vless", UUID, st, mux=False)
    o["settings"].update({"address": address, "port": port})
    c = cfg([o], [{"tag": "block", "protocol": "blackhole"}] if limited else None,
            routing={"rules": [{"type": "field", "network": "udp", "port": "443", "outboundTag": "block"}]} if limited else None)
    c["inbounds"][0]["port"] = socks_port
    if limited and up:
        c["inbounds"][0]["streamSettings"] = {"sockopt": RCVBUF_OPT}
        c["policy"] = SMALL_POLICY
    return c


def team(n_on=2):
    """2.99.57: نفس TeamBridge.configJson — «أسرع 4 مع بعض»: كل الطرق مخارج في محرّك واحد، ومدخل لكل طريق للفحص، والموزّع على الشغّالين"""
    lanes = [hy("", "", 0, 0, os.urandom(32).hex(), port=443)["outbounds"][0], hy("", rnd_pass(), 0, 0, "", port=53)["outbounds"][0],
             out("vless", UUID, stream("ws", "tls", alpn=["http/1.1"]), mux=False),
             {"protocol": "socks", "settings": {"address": "127.0.0.1", "port": 1090}}]   # AmneziaWG: برنامج لوحده
    ids = ["w%02d" % i for i in range(len(lanes))]
    ins = [socks()]
    for i, (o, t) in enumerate(zip(lanes, ids)):
        o["tag"] = t
        ins.append(dict(socks(), tag="in." + t, port=1100 + i))
    rules = [{"type": "field", "ruleTag": "one." + t, "inboundTag": ["in." + t], "outboundTag": t} for t in ids]
    rules.append({"type": "field", "ruleTag": "team", "inboundTag": ["socks-in"], "balancerTag": "team"})
    return {"log": {"loglevel": "warning", "access": "none"}, "inbounds": ins,
            "outbounds": [{"tag": "none", "protocol": "blackhole"}] + lanes,
            "routing": {"rules": rules, "balancers": [{"tag": "team", "selector": ids[:n_on], "strategy": {"type": "roundRobin"}}]},
            "stats": {}, "policy": {"system": {"statsOutboundUplink": True, "statsOutboundDownlink": True}},
            "api": {"tag": "api", "listen": "127.0.0.1:1200", "services": ["RoutingService"]},
            "metrics": {"tag": "metrics", "listen": "127.0.0.1:1201"}}


def main(out_dir):
    os.makedirs(out_dir, exist_ok=True)
    ss_key = base64.b64encode(os.urandom(16)).decode()
    pbk = base64.urlsafe_b64encode(os.urandom(32)).decode().rstrip("=")
    sid = os.urandom(8).hex()
    tro = rnd_pass()
    # 2.99.3: وقت حد الرفع — مخزن إرسال صغير لاتصالات Xray للوسيط (XrayBridge.sndBufOpt) + منع QUIC
    limited_ws = stream("ws", "tls", alpn=["http/1.1"])
    limited_ws["sockopt"] = {"customSockopt": [{"network": "tcp", "level": "1", "opt": "7", "value": "32768", "type": "int"}]}
    # 2.99.4: ومدخل SOCKS بمخزن استقبال صغير + مخزن Xray 4 كيلو (XrayBridge.rcvBufOpt)
    limited_cfg = cfg([out("vless", UUID, limited_ws)], [{"tag": "block", "protocol": "blackhole"}],
                      routing={"rules": [{"type": "field", "network": "udp", "port": "443", "outboundTag": "block"}]})
    limited_cfg["inbounds"][0]["streamSettings"] = {"sockopt": RCVBUF_OPT}
    limited_cfg["policy"] = SMALL_POLICY
    files = {
        "vless-ws-tls": cfg([out("vless", UUID, stream("ws", "tls", alpn=["http/1.1"]))]),
        "vless-ws-tls-speed-limit": limited_cfg,
        "trojan-ws-tls-fragment": cfg([out("trojan", tro, stream("ws", "tls", alpn=["http/1.1"], frag=True))], [frag]),
        "ss2022-ws-tls": cfg([out("shadowsocks", ss_key, stream("ws", "tls", path="/ss", alpn=["http/1.1"]), mux=False)]),
        "vmess-httpupgrade-tls": cfg([out("vmess", UUID, stream("httpupgrade", "tls", alpn=["http/1.1"]))]),
        "vless-xhttp-tls": cfg([out("vless", UUID, stream("xhttp", "tls", path="/xh", alpn=["h2", "http/1.1"], xmode="packet-up"), mux=False)]),
        "vless-grpc-tls": cfg([out("vless", UUID, stream("grpc", "tls", alpn=["h2"]), mux=False)]),
        "vless-reality-vision": cfg([out("vless", UUID, stream("tcp", "reality", sni="www.microsoft.com", pbk=pbk, sid=sid),
                                         flow="xtls-rprx-vision", mux=False)]),
        # 2.99.51 (#101): التقسيم على Reality
        "vless-reality-vision-fragment": cfg([out("vless", UUID, stream("tcp", "reality", sni="www.google.com", pbk=pbk, sid=sid, frag=True),
                                                  flow="xtls-rprx-vision", mux=False)], [frag]),
        "auto-balancer-blockquic": cfg(
            [out("vless", UUID, stream("ws", "tls", alpn=["http/1.1"])),
             out("trojan", tro, stream("ws", "tls", path="/trojan", alpn=["http/1.1"]))],
            [{"tag": "block", "protocol": "blackhole"}],
            routing={"balancers": [{"tag": "auto", "selector": ["proxy-"], "strategy": {"type": "leastPing"}, "fallbackTag": "proxy-vless"}],
                     "rules": [{"type": "field", "network": "udp", "port": "443", "outboundTag": "block"},
                               {"type": "field", "inboundTag": ["socks-in"], "balancerTag": "auto"}]},
            observatory={"subjectSelector": ["proxy-"], "probeURL": "http://www.gstatic.com/generate_204",
                         "probeInterval": "30s", "enableConcurrency": True}),
    }
    # 2.99.36: أشكال التقسيم الجديدة (TlsTricks.FRAG_MODES) + ECH (TlsTricks.ECH_DOH)
    for m, (pk, ln, iv) in {"tiny": ("tlshello", "1-3", "1-2"), "slow": ("tlshello", "20-40", "30-60"),
                            "split": ("1-3", "10-30", "5-10"), "tiny2": ("tlshello", "5-15", "0")}.items():
        fm = {"tag": "frag", "protocol": "freedom", "settings": {"fragment": {"packets": pk, "length": ln, "interval": iv}}}
        files["vless-ws-tls-fragment-" + m] = cfg([out("vless", UUID, stream("ws", "tls", alpn=["http/1.1"], frag=True))], [fm])
    ech_st = stream("ws", "tls", alpn=["http/1.1"])
    ech_st["tlsSettings"].update({"echConfigList": "https://1.1.1.1/dns-query"})
    files["vless-ws-tls-ech"] = cfg([out("vless", UUID, ech_st)])
    pin = os.urandom(32).hex()
    files["hysteria-xray-hop-obfs-limit"] = hy("20000-40000", rnd_pass(), 500, 1000, pin)
    files["hysteria-xray-down-limit-only"] = hy("", "", 0, 1000, pin)
    files["hysteria-xray-no-chrome-parrot"] = hy("20000-40000", "", 0, 0, pin, parrot=False)
    files["hysteria-xray-plain"] = hy("", "", 0, 0, pin)
    files["vless-xhttp-h3"] = xh3()
    files["vless-xhttp-h3-speed-limit"] = xh3(up=500, limited=True)
    files["vless-xhttp-h3-short-idle-no-parrot"] = xh3(long_idle=False, parrot=False)
    files["hysteria-xray-pin-colons"] = hy("", "", 0, 0, ":".join(pin[i:i + 2] for i in range(0, 64, 2)).upper())
    files["team-fast-lanes"] = team()
    for n, c in files.items():
        with open(os.path.join(out_dir, n + ".json"), "w") as f:
            json.dump(c, f, indent=2)
    print(f"{len(files)} إعداد في {out_dir}")


if __name__ == "__main__":
    main(sys.argv[1])
