//! عميل TLS 1.3 صغير (RFC 8446) لـ cfdeep: بيكمّل المصافحة باسمنا ويتأكد من الشهادة ويبعت طلب HTTP صغير. من غير socket
//! جواه (بايتات داخلة وبايتات طالعة)، فاللي بيستخدمه هو اللي بيحكم في المهل ويعرف اتقطع فين بالظبط.
//!
//! ليه مش rustls؟ (1) شكل ClientHello يفضل زي `snscan tls` ونتحكم فيه. (2) الحجم. الشكل قريب من متصفح بس **مش Chrome الحالي**
//! (من غير GREASE ولا X25519MLKEM768، فالرسالة حزمة واحدة مش اتنين) — عشان كده نجاح الفحص مش حكم نهائي: الحكم اختبار Xray الكامل.
//! **مش بيعدّي عليه أي بيانات للمستخدم** — فحص بس، والنفق نفسه Xray.
//! اللي مش مدعوم (HelloRetryRequest، شهادة عميل، 0-RTT): بيرجع خطأ واضح.

use crate::cert::{signed_by, Roots};
use crate::tls::hello;
use crate::util::Rng;
use aes_gcm::aead::{array::Array, AeadInOut, KeyInit};
use hmac::{Hmac, Mac};
use sha2::{Digest, Sha256, Sha384};
use std::sync::Arc;
use x25519_dalek::{PublicKey, StaticSecret};

#[derive(Debug, PartialEq, Eq, Clone)]
pub enum Fail {
    /// الخادم رفض (رقم رسالة TLS)
    Alert(u8),
    /// الرد مش TLS أصلاً (وسيط في السكة)
    NotTls,
    /// الخادم اختار TLS 1.2 — الاسم وصل، بس العميل ده مابيكمّلش
    Old,
    /// الشهادة مش لينا أو مش من جذر معروف (وسيط بيفك التشفير، أو عنوان بيخدم مواقع تانية)
    Cert(String),
    Proto(&'static str),
}

// ---------- الحسابات ----------

#[derive(Clone, Copy, PartialEq)]
pub enum Hash { S256, S384 }

impl Hash {
    fn len(self) -> usize { if self == Hash::S256 { 32 } else { 48 } }

    fn digest(self, b: &[u8]) -> Vec<u8> {
        match self { Hash::S256 => Sha256::digest(b).to_vec(), Hash::S384 => Sha384::digest(b).to_vec() }
    }

    /// HMAC — وهو نفسه HKDF-Extract(salt, ikm)
    pub fn mac(self, key: &[u8], msg: &[u8]) -> Vec<u8> {
        fn go<M: Mac + KeyInit>(key: &[u8], msg: &[u8]) -> Vec<u8> {
            let mut m = <M as KeyInit>::new_from_slice(key).expect("hmac key");
            m.update(msg);
            m.finalize().into_bytes().to_vec()
        }
        match self { Hash::S256 => go::<Hmac<Sha256>>(key, msg), Hash::S384 => go::<Hmac<Sha384>>(key, msg) }
    }

    /// HKDF-Expand-Label
    pub fn label(self, secret: &[u8], label: &str, ctx: &[u8], len: usize) -> Vec<u8> {
        let mut info = vec![(len >> 8) as u8, len as u8, (label.len() + 6) as u8];
        info.extend_from_slice(b"tls13 ");
        info.extend_from_slice(label.as_bytes());
        info.push(ctx.len() as u8);
        info.extend_from_slice(ctx);
        let (mut out, mut t, mut i) = (Vec::new(), Vec::new(), 1u8);
        while out.len() < len {
            t.extend_from_slice(&info);
            t.push(i);
            t = self.mac(secret, &t);
            out.extend_from_slice(&t);
            i += 1;
        }
        out.truncate(len);
        out
    }
}

pub enum Aead { A128(aes_gcm::Aes128Gcm), A256(aes_gcm::Aes256Gcm), Cha(chacha20poly1305::ChaCha20Poly1305) }

impl Aead {
    pub fn new(suite: u16, key: &[u8]) -> Option<Aead> {
        Some(match suite {
            0x1301 => Aead::A128(aes_gcm::Aes128Gcm::new_from_slice(key).ok()?),
            0x1302 => Aead::A256(aes_gcm::Aes256Gcm::new_from_slice(key).ok()?),
            0x1303 => Aead::Cha(chacha20poly1305::ChaCha20Poly1305::new_from_slice(key).ok()?),
            _ => return None,
        })
    }

    /// بيشفّر [b] مكانه وبيزوّد التوقيع في الآخر
    pub fn seal(&self, nonce: &[u8; 12], aad: &[u8], b: &mut Vec<u8>) {
        let n = Array(*nonce);
        let tag: [u8; 16] = match self {
            Aead::A128(c) => c.encrypt_inout_detached(&n, aad, b.as_mut_slice().into()).map(|t| t.0),
            Aead::A256(c) => c.encrypt_inout_detached(&n, aad, b.as_mut_slice().into()).map(|t| t.0),
            Aead::Cha(c) => c.encrypt_inout_detached(&n, aad, b.as_mut_slice().into()).map(|t| t.0),
        }.unwrap_or_default();
        b.extend_from_slice(&tag);
    }

    /// بيفك [b] (آخره التوقيع)
    pub fn open(&self, nonce: &[u8; 12], aad: &[u8], b: &[u8]) -> Option<Vec<u8>> {
        let (c, tag) = b.split_at_checked(b.len().checked_sub(16)?)?;
        let (n, tag, mut p) = (Array(*nonce), Array(<[u8; 16]>::try_from(tag).ok()?), c.to_vec());
        match self {
            Aead::A128(k) => k.decrypt_inout_detached(&n, aad, p.as_mut_slice().into(), &tag),
            Aead::A256(k) => k.decrypt_inout_detached(&n, aad, p.as_mut_slice().into(), &tag),
            Aead::Cha(k) => k.decrypt_inout_detached(&n, aad, p.as_mut_slice().into(), &tag),
        }.ok()?;
        Some(p)
    }
}

/// مفتاح اتجاه واحد
struct Keys { aead: Aead, iv: [u8; 12], seq: u64 }

impl Keys {
    fn new(h: Hash, suite: u16, secret: &[u8]) -> Option<Keys> {
        let klen = if suite == 0x1301 { 16 } else { 32 };
        Some(Keys { aead: Aead::new(suite, &h.label(secret, "key", &[], klen))?, iv: h.label(secret, "iv", &[], 12).try_into().ok()?, seq: 0 })
    }

    fn nonce(&mut self) -> [u8; 12] {
        let mut n = self.iv;
        for (a, b) in n[4..].iter_mut().zip(self.seq.to_be_bytes()) { *a ^= b; }
        self.seq += 1;
        n
    }

    fn seal(&mut self, typ: u8, data: &[u8], out: &mut Vec<u8>) {
        let mut b = data.to_vec();
        b.push(typ);
        let len = b.len() + 16;
        let aad = [0x17, 3, 3, (len >> 8) as u8, len as u8];
        let n = self.nonce();
        self.aead.seal(&n, &aad, &mut b);
        out.extend_from_slice(&aad);
        out.extend_from_slice(&b);
    }

    /// (نوع المحتوى، المحتوى)
    fn open(&mut self, head: &[u8], body: &[u8]) -> Option<(u8, Vec<u8>)> {
        let n = self.nonce();
        let mut p = self.aead.open(&n, head, body)?;
        while p.last() == Some(&0) { p.pop(); }
        Some((p.pop()?, p))
    }
}

// ---------- العميل ----------

#[derive(PartialEq, Clone, Copy)]
enum St { Hello, Flight, Ready }

pub struct Tls {
    name: String,
    roots: Arc<Roots>,
    secret: StaticSecret,
    session: [u8; 32],
    st: St,
    /// كل رسائل المصافحة لحد دلوقتي (للحسابات)
    script: Vec<u8>,
    inp: Vec<u8>,
    hs: Vec<u8>,
    hash: Hash,
    suite: u16,
    master: Vec<u8>,
    c_hs: Vec<u8>,
    s_hs: Vec<u8>,
    rd: Option<Keys>,
    wr: Option<Keys>,
    certs: Vec<Vec<u8>>,
    signed: bool,
    /// بايتات لازم تتبعت
    pub out: Vec<u8>,
    /// بيانات HTTP اللي وصلت
    pub plain: Vec<u8>,
    /// الخادم قفل الاتصال بأدب
    pub closed: bool,
}

fn be(b: &[u8]) -> usize { b.iter().fold(0, |a, x| (a << 8) | *x as usize) }

/// بيقطع من أول [b] حقل طوله مكتوب في [n] بايت
fn field<'a>(b: &mut &'a [u8], n: usize) -> Option<&'a [u8]> {
    let l = be(b.get(..n)?);
    let r = b.get(n..n + l)?;
    *b = &b[n + l..];
    Some(r)
}

impl Tls {
    pub fn new(name: &str, roots: Arc<Roots>, rng: &mut Rng) -> Tls {
        let secret = StaticSecret::from(rng.bytes::<32>());
        let session = rng.bytes::<32>();
        let rec = hello(name, &rng.bytes::<32>(), &session, PublicKey::from(&secret).as_bytes(), &["http/1.1"]);
        Tls { name: name.into(), roots, secret, session, st: St::Hello, script: rec[5..].to_vec(), inp: Vec::new(), hs: Vec::new(),
              hash: Hash::S256, suite: 0, master: Vec::new(), c_hs: Vec::new(), s_hs: Vec::new(), rd: None, wr: None, certs: Vec::new(),
              signed: false, out: rec, plain: Vec::new(), closed: false }
    }

    /// المصافحة خلصت والشهادة لينا
    pub fn ready(&self) -> bool { self.st == St::Ready }

    pub fn send(&mut self, data: &[u8]) {
        if let Some(k) = self.wr.as_mut() { for c in data.chunks(16_000) { k.seal(0x17, c, &mut self.out); } }
    }

    /// بايتات من الشبكة
    pub fn feed(&mut self, b: &[u8]) -> Result<(), Fail> {
        self.inp.extend_from_slice(b);
        let mut at = 0;
        let r = loop {
            let left = &self.inp[at..];
            if left.first().is_some_and(|t| !(0x14..=0x17).contains(t)) || left.get(1).is_some_and(|v| *v != 3) { break Err(Fail::NotTls); }
            if left.len() < 5 { break Ok(()); }
            let len = be(&left[3..5]);
            if len > 16_640 { break Err(Fail::NotTls); }
            if left.len() < 5 + len { break Ok(()); }
            let rec = left[..5 + len].to_vec();
            at += 5 + len;
            if let Err(e) = self.record(&rec) { break Err(e); }
        };
        self.inp.drain(..at);
        r
    }

    fn record(&mut self, rec: &[u8]) -> Result<(), Fail> {
        let (head, body) = rec.split_at(5);
        let (typ, body) = match (head[0], self.rd.as_mut()) {
            (0x14, _) => return Ok(()),   // ChangeCipherSpec (توافق مع TLS 1.2)
            (0x17, Some(k)) => k.open(head, body).ok_or(Fail::Proto("decrypt"))?,
            (0x17, None) => return Err(Fail::Proto("early data")),
            (t, None) => (t, body.to_vec()),
            (0x15, Some(_)) => (0x15, body.to_vec()),
            _ => return Err(Fail::Proto("plain record")),
        };
        match typ {
            0x15 => match body.get(1) { Some(0) => { self.closed = true; Ok(()) } a => Err(Fail::Alert(a.copied().unwrap_or(0))) },
            0x17 if self.st == St::Ready => { self.plain.extend_from_slice(&body); Ok(()) }
            0x16 => {
                self.hs.extend_from_slice(&body);
                while self.hs.len() >= 4 {
                    let n = 4 + be(&self.hs[1..4]);
                    if n > 200_000 { return Err(Fail::Proto("message size")); }
                    if self.hs.len() < n { break; }
                    let m: Vec<u8> = self.hs.drain(..n).collect();
                    self.message(&m)?;
                }
                Ok(())
            }
            _ => Err(Fail::Proto("record type")),
        }
    }

    fn message(&mut self, m: &[u8]) -> Result<(), Fail> {
        let body = &m[4..];
        match (self.st, m[0]) {
            (St::Hello, 2) => { self.server_hello(m)?; self.st = St::Flight; }
            (St::Flight, 8) => self.script.extend_from_slice(m),
            (St::Flight, 11) if self.certs.is_empty() => {
                self.script.extend_from_slice(m);
                self.certs = Self::cert_list(body).ok_or(Fail::Proto("certificate"))?;
                self.roots.verify(&self.name, &self.certs).map_err(Fail::Cert)?;
            }
            (St::Flight, 15) if !self.certs.is_empty() => {
                if body.len() < 4 { return Err(Fail::Proto("certificate verify")); }
                let mut msg = vec![0x20u8; 64];
                msg.extend_from_slice(b"TLS 1.3, server CertificateVerify\0");
                msg.extend_from_slice(&self.hash.digest(&self.script));
                if !signed_by(&self.certs[0], be(&body[..2]) as u16, &msg, &body[4..]) { return Err(Fail::Cert("bad handshake signature".into())); }
                self.signed = true;
                self.script.extend_from_slice(m);
            }
            (St::Flight, 20) if self.signed => {
                let k = self.hash.label(&self.s_hs, "finished", &[], self.hash.len());
                if self.hash.mac(&k, &self.hash.digest(&self.script)) != body { return Err(Fail::Proto("finished")); }
                self.script.extend_from_slice(m);
                self.finish().ok_or(Fail::Proto("keys"))?;
                self.st = St::Ready;
            }
            (St::Ready, 4) => {}   // تذكرة جلسة
            (St::Ready, 24) => return Err(Fail::Proto("key update")),   // اتصالاتنا أقصر من كده بكتير
            _ => return Err(Fail::Proto("message order")),
        }
        Ok(())
    }

    fn server_hello(&mut self, m: &[u8]) -> Result<(), Fail> {
        const HRR: [u8; 8] = [0xCF, 0x21, 0xAD, 0x74, 0xE5, 0x9A, 0x61, 0x11];
        let bad = Fail::Proto("server hello");
        let b = &m[4..];
        if b.len() < 38 { return Err(bad); }
        if b[2..10] == HRR { return Err(Fail::Proto("hello retry")); }
        let mut r = &b[34..];
        let session = field(&mut r, 1).ok_or(bad.clone())?;
        if r.len() < 3 { return Err(bad); }
        let suite = be(&r[..2]) as u16;
        r = &r[3..];
        let mut exts = field(&mut r, 2).unwrap_or(&[]);
        let (mut tls13, mut share) = (false, None);
        while exts.len() >= 4 {
            let t = be(&exts[..2]);
            exts = &exts[2..];
            let d = field(&mut exts, 2).ok_or(bad.clone())?;
            match t {
                43 => tls13 = d == [3, 4],
                51 if d.len() == 36 && d[..4] == [0, 0x1d, 0, 32] => share = <[u8; 32]>::try_from(&d[4..]).ok(),
                _ => {}
            }
        }
        if !tls13 { return Err(Fail::Old); }
        if session != self.session { return Err(bad); }
        let dh = self.secret.diffie_hellman(&PublicKey::from(share.ok_or(bad.clone())?));
        if !dh.was_contributory() { return Err(bad); }
        self.script.extend_from_slice(m);
        self.suite = suite;
        self.hash = if suite == 0x1302 { Hash::S384 } else { Hash::S256 };
        let (h, zero) = (self.hash, vec![0u8; self.hash.len()]);
        let derived = |s: &[u8]| h.label(s, "derived", &h.digest(&[]), h.len());
        let early = h.mac(&zero, &zero);
        let hs = h.mac(&derived(&early), dh.as_bytes());
        let th = h.digest(&self.script);
        self.c_hs = h.label(&hs, "c hs traffic", &th, h.len());
        self.s_hs = h.label(&hs, "s hs traffic", &th, h.len());
        self.master = h.mac(&derived(&hs), &zero);
        self.rd = Some(Keys::new(h, suite, &self.s_hs).ok_or(bad)?);
        Ok(())
    }

    fn cert_list(mut b: &[u8]) -> Option<Vec<Vec<u8>>> {
        field(&mut b, 1)?;
        let mut l = field(&mut b, 3)?;
        let mut out = Vec::new();
        while !l.is_empty() {
            out.push(field(&mut l, 3)?.to_vec());
            field(&mut l, 2)?;
        }
        if out.is_empty() { None } else { Some(out) }
    }

    /// Finished بتاعنا ومفاتيح البيانات
    fn finish(&mut self) -> Option<()> {
        let h = self.hash;
        let th = h.digest(&self.script);
        let k = h.label(&self.c_hs, "finished", &[], h.len());
        let mut m = vec![20, 0, 0, h.len() as u8];
        m.extend_from_slice(&h.mac(&k, &th));
        self.out.extend_from_slice(&[0x14, 3, 3, 0, 1, 1]);
        Keys::new(h, self.suite, &self.c_hs)?.seal(0x16, &m, &mut self.out);
        self.wr = Some(Keys::new(h, self.suite, &h.label(&self.master, "c ap traffic", &th, h.len()))?);
        self.rd = Some(Keys::new(h, self.suite, &h.label(&self.master, "s ap traffic", &th, h.len()))?);
        Some(())
    }
}

#[cfg(test)]
pub mod tests {
    use super::*;
    use rustls_pki_types::{pem::PemObject, CertificateDer};
    use std::io::{Read, Write};
    use std::net::TcpStream;
    use std::process::{Child, Command, Stdio};

    fn hex(s: &str) -> Vec<u8> { (0..s.len()).step_by(2).map(|i| u8::from_str_radix(&s[i..i + 2], 16).unwrap()).collect() }

    #[test]
    fn key_schedule_matches_rfc8448() {
        let h = Hash::S256;
        let early = h.mac(&[0; 32], &[0; 32]);
        assert_eq!(early, hex("33ad0a1c607ec03b09e6cd9893680ce210adf300aa1f2660e1b22e10f170f92a"));
        assert_eq!(h.label(&early, "derived", &h.digest(&[]), 32), hex("6f2615a108c702c5678f54fc9dbab69716c076189c48250cebeac3576c3611ba"));
        // مفاتيح الخادم في المصافحة من نفس المثال
        let s = hex("b67b7d690cc16c4e75e54213cb2d37b4e9c912bcded9105d42befd59d391ad38");
        assert_eq!(h.label(&s, "key", &[], 16), hex("3fce516009c21727d0f2e4e86ee403bc"));
        assert_eq!(h.label(&s, "iv", &[], 12), hex("5d313eb2671276ee13000b30"));
    }

    /// جذر RSA ← شهادة لـ [names] بمفتاح [key] — بـ openssl (موجود على جهاز البناء)
    pub struct Pki { pub dir: std::path::PathBuf }
    impl Pki {
        pub fn new(tag: &str, names: &str, key: &[&str]) -> Pki { Pki::dated(tag, names, key, "2") }
        /// [days] = "0": بتنتهي في نفس الثانية اللي اتعملت فيها (التواريخ بالتفصيل في cert.rs)
        pub fn dated(tag: &str, names: &str, key: &[&str], days: &str) -> Pki {
            let dir = std::env::temp_dir().join(format!("snscan-{}-{tag}", std::process::id()));
            std::fs::create_dir_all(&dir).unwrap();
            let p = Pki { dir };
            let ok = |a: &[&str]| assert!(Command::new("openssl").current_dir(&p.dir).args(a).stderr(Stdio::null()).stdout(Stdio::null()).status().unwrap().success(), "{a:?}");
            std::fs::write(p.dir.join("ext"), format!("basicConstraints=CA:FALSE\nextendedKeyUsage=serverAuth\nsubjectAltName={names}\n")).unwrap();
            ok(&["req", "-x509", "-newkey", "rsa:2048", "-nodes", "-days", "2", "-subj", "/CN=Test Root", "-keyout", "ca.key", "-out", "ca.pem"]);
            ok(&[&["genpkey", "-out", "leaf.key"], key].concat());
            ok(&["req", "-new", "-key", "leaf.key", "-subj", "/CN=leaf", "-out", "leaf.csr"]);
            ok(&["x509", "-req", "-in", "leaf.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-set_serial", "7", "-sha256", "-days", days, "-extfile", "ext", "-out", "leaf.pem"]);
            p
        }
        pub fn roots(&self) -> Arc<Roots> { Arc::new(Roots::load(&[self.dir.join("ca.pem").to_string_lossy().into()])) }
        /// 2.99.91 (#171): الاختبارات بتشتغل مع بعض، فالمنفذ الفاضي ممكن اختبار تاني ياخده قبل openssl (s_server بيقفل ←
        /// نجرّب منفذ تاني)، وopenssl على جهاز البناء ساعات بياخد أكتر من 4 ثواني يقوم (كنا بنكمّل والاتصال يفشل)
        pub fn serve(&self, extra: &[&str]) -> (Child, String) {
            for _ in 0..5 {
                let port = std::net::TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap().port();
                let a = format!("127.0.0.1:{port}");
                let mut c = Command::new("openssl").current_dir(&self.dir).args(["s_server", "-accept", &a, "-cert", "leaf.pem", "-key", "leaf.key", "-www"]).args(extra)
                    .stdin(Stdio::null()).stdout(Stdio::null()).stderr(Stdio::null()).spawn().unwrap();
                for _ in 0..750 {
                    if c.try_wait().unwrap().is_some() { break; }
                    if TcpStream::connect(&a).is_ok() { return (c, a); }
                    std::thread::sleep(std::time::Duration::from_millis(20));
                }
                let _ = c.kill(); let _ = c.wait();
            }
            panic!("openssl s_server ماقامش")
        }
    }
    impl Drop for Pki { fn drop(&mut self) { let _ = std::fs::remove_dir_all(&self.dir); } }

    const P256: [&str; 4] = ["-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256"];

    /// مصافحة وطلب. [touch] بيلمس بايتات الخادم (بيقلّد وسيط)
    fn talk(addr: &str, name: &str, roots: Arc<Roots>, touch: &dyn Fn(usize, &mut [u8])) -> Result<String, Fail> {
        let mut t = Tls::new(name, roots, &mut Rng::new());
        let mut s = TcpStream::connect(addr).unwrap();
        s.set_read_timeout(Some(std::time::Duration::from_secs(5))).unwrap();
        let (mut b, mut at, mut asked) = ([0u8; 700], 0, false);
        while !String::from_utf8_lossy(&t.plain).contains("HTTP/1.0 200") {
            if t.ready() && !asked { t.send(b"GET / HTTP/1.0\r\n\r\n"); asked = true; }
            s.write_all(&std::mem::take(&mut t.out)).unwrap();
            let n = s.read(&mut b).unwrap_or(0);
            if n == 0 { return Err(Fail::Proto("eof")); }
            touch(at, &mut b[..n]);
            at += n;
            t.feed(&b[..n])?;
        }
        Ok(String::from_utf8_lossy(&t.plain).into())
    }

    #[test]
    fn talks_to_openssl_with_every_suite_and_key() {
        for (tag, key) in [("p256", &["-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256"][..]),
                           ("p384", &["-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-384"]), ("rsa", &["-algorithm", "RSA"])] {
            let p = Pki::new(tag, "DNS:a.example", key);
            for suite in ["TLS_AES_128_GCM_SHA256", "TLS_AES_256_GCM_SHA384", "TLS_CHACHA20_POLY1305_SHA256"] {
                let (mut c, a) = p.serve(&["-tls1_3", "-ciphersuites", suite]);
                let r = talk(&a, "a.example", p.roots(), &|_, _| {});
                let _ = c.kill(); let _ = c.wait();
                assert!(r.as_ref().is_ok_and(|r| r.contains(suite)), "{tag} {suite}: {r:?}");
            }
        }
    }

    #[test]
    fn refuses_what_is_not_ours() {
        let p = Pki::new("bad", "DNS:a.example,DNS:*.w.example", &P256);
        let other = Pki::new("other", "DNS:a.example", &P256);
        let (mut c, a) = p.serve(&["-tls1_3"]);
        let no = |_: usize, _: &mut [u8]| {};
        assert!(talk(&a, "x.w.example", p.roots(), &no).is_ok());
        assert!(matches!(talk(&a, "b.example", p.roots(), &no), Err(Fail::Cert(_))));
        assert!(matches!(talk(&a, "a.example", other.roots(), &no), Err(Fail::Cert(_))));
        assert!(matches!(talk(&a, "a.example", Arc::new(Roots::none()), &no), Err(Fail::Cert(_))));
        // بايت واحد اتغيّر في السكة: في مفتاح ServerHello، أو جوه الشهادة المتشفّرة
        for i in [100, 400] { assert!(matches!(talk(&a, "a.example", p.roots(), &|at, b| if at <= i && i < at + b.len() { b[i - at] ^= 1 }), Err(Fail::Proto(_)))); }
        let _ = c.kill(); let _ = c.wait();
        let old = Pki::dated("old", "DNS:a.example", &P256, "0");   // بتنتهي في نفس الثانية (openssl 3.5 بيرفض السالب)
        std::thread::sleep(std::time::Duration::from_millis(1200));
        let (mut c, a) = old.serve(&["-tls1_3"]);
        let r = talk(&a, "a.example", old.roots(), &no);
        let _ = c.kill(); let _ = c.wait();
        assert!(matches!(&r, Err(Fail::Cert(_))), "{r:?}");
        let (mut c, a) = p.serve(&["-tls1_2"]);
        let r = talk(&a, "a.example", p.roots(), &no);
        let _ = c.kill(); let _ = c.wait();
        assert!(matches!(r, Err(Fail::Old | Fail::Alert(_))), "{r:?}");
        let mut t = Tls::new("a.example", p.roots(), &mut Rng::new());
        assert_eq!(t.feed(b"HTTP/1.1 302 Found\r\n"), Err(Fail::NotTls));
    }

    /// خادم TLS 1.3 مكتوب هنا عشان نقدر نغلط بإيدينا: الشهادة سليمة ولينا، والتوقيع بمفتاح [key] على سجل المصافحة + [junk].
    /// ده الوسيط اللي ناسخ شهادتنا ومامعاهوش مفتاحها
    fn forged(p: &Pki, key: &std::path::Path, junk: &[u8], skip_verify: bool, spoil_finished: bool) -> Result<bool, Fail> {
        let mut rng = Rng::new();
        let mut t = Tls::new("a.example", p.roots(), &mut rng);
        let hello = std::mem::take(&mut t.out);
        let at = hello.windows(6).position(|w| w == [0, 0x24, 0, 0x1d, 0, 0x20]).unwrap() + 6;
        let theirs = PublicKey::from(<[u8; 32]>::try_from(&hello[at..at + 32]).unwrap());
        let me = StaticSecret::from(rng.bytes::<32>());
        let msg = |t: u8, b: &[u8]| [&[t, 0, (b.len() >> 8) as u8, b.len() as u8], b].concat();
        let exts = [&[0, 43, 0, 2, 3, 4, 0, 51, 0, 36, 0, 0x1d, 0, 32], &PublicKey::from(&me).as_bytes()[..]].concat();
        let sh = msg(2, &[&[3, 3][..], &rng.bytes::<32>(), &[32], &t.session, &[0x13, 1, 0, 0, exts.len() as u8], &exts].concat());
        let (h, zero) = (Hash::S256, [0u8; 32]);
        let mut script = [&hello[5..], &sh].concat();
        let hs = h.mac(&h.label(&h.mac(&zero, &zero), "derived", &h.digest(&[]), 32), me.diffie_hellman(&theirs).as_bytes());
        let secret = h.label(&hs, "s hs traffic", &h.digest(&script), 32);
        let mut wr = Keys::new(h, 0x1301, &secret).unwrap();
        let mut wire = [&[0x16, 3, 3, 0, sh.len() as u8], &sh[..]].concat();
        let der = CertificateDer::from_pem_file(p.dir.join("leaf.pem")).unwrap();
        let n = der.len();
        let cert = msg(11, &[&[0, 0, ((n + 5) >> 8) as u8, (n + 5) as u8, 0, (n >> 8) as u8, n as u8], &der[..], &[0, 0]].concat());
        script.extend(msg(8, &[0, 0])); script.extend(&cert);
        let signed = [&[0x20; 64], &b"TLS 1.3, server CertificateVerify\0"[..], &h.digest(&[&script[..], junk].concat())].concat();
        let f = p.dir.join(format!("tbs{}", rng.next()));
        std::fs::write(&f, signed).unwrap();
        let sig = Command::new("openssl").args(["dgst", "-sha256", "-sign"]).arg(key).arg(&f).output().unwrap().stdout;
        let cv = msg(15, &[&[4, 3, 0, sig.len() as u8], &sig[..]].concat());
        wr.seal(0x16, &msg(8, &[0, 0]), &mut wire);
        wr.seal(0x16, &cert, &mut wire);
        if !skip_verify { script.extend(&cv); wr.seal(0x16, &cv, &mut wire); }
        let mut fin = h.mac(&h.label(&secret, "finished", &[], 32), &h.digest(&script));
        if spoil_finished { fin[31] ^= 1; }
        wr.seal(0x16, &msg(20, &fin), &mut wire);
        let r = t.feed(&wire);
        assert!(r.is_ok() || !t.ready() && t.out.is_empty(), "sent something after a failure");
        r.map(|_| t.ready())
    }

    #[test]
    fn a_copied_certificate_is_not_enough() {
        let (p, thief) = (Pki::new("cv", "DNS:a.example", &P256), Pki::new("thief", "DNS:a.example", &P256));
        let key = p.dir.join("leaf.key");
        assert_eq!(forged(&p, &key, b"", false, false), Ok(true));   // الخادم ده نفسه سليم لما مانغلطش
        let bad = Err(Fail::Cert("bad handshake signature".into()));
        assert_eq!(forged(&p, &thief.dir.join("leaf.key"), b"", false, false), bad);   // مفتاح تاني
        assert_eq!(forged(&p, &key, b"x", false, false), bad);                         // توقيع مصافحة تانية (إعادة)
        assert_eq!(forged(&p, &key, b"", true, false), Err(Fail::Proto("message order")));   // من غير توقيع خالص
        assert_eq!(forged(&p, &key, b"", false, true), Err(Fail::Proto("finished")));
    }
}
