//! `snscan tls`: مصافحة TLS خام باسم معيّن (SNI) على عناوين كتير مرة واحدة — من غير تشفير ولا مكتبات:
//! بنبعت ClientHello (TLS 1.3 + 1.2) ونشوف أول رد بس. ده بيقول الشبكة بتعمل إيه مع الاسم ده على العنوان ده.
//!
//!   snscan tls --sni NAME [--timeout-ms 3000] [--threads 32] host:port...
//!   (--sni "" = فتح اتصال TCP بس)
//!
//! سطر JSON لكل عنوان: {"target":"h:p","r":"...","ms":N}
//!   hello       الخادم ردّ ServerHello — الاسم عدّى الشبكة ووصل
//!   alert       الخادم ردّ برسالة رفض TLS — وصلنا له، بس مش عايز الاسم ده
//!   other       رد مش TLS (وسيط في السكة، صفحة تسجيل دخول…)
//!   open        (من غير SNI) الاتصال اتفتح
//!   tls_reset   الاتصال اتفتح واتقطع بعد الاسم (فلتر بالاسم غالباً)
//!   tls_timeout الاتصال اتفتح ومفيش رد على الاسم
//!   timeout / refused / reset / unreach / dns   فشل فتح الاتصال نفسه

use crate::util::{esc, Opts, Rng};
use std::collections::VecDeque;
use std::io::{ErrorKind, Read, Write};
use std::net::{SocketAddr, TcpStream, ToSocketAddrs};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

fn u16be(v: usize) -> [u8; 2] { [(v >> 8) as u8, v as u8] }

fn ext(out: &mut Vec<u8>, typ: u16, data: &[u8]) {
    out.extend_from_slice(&typ.to_be_bytes());
    out.extend_from_slice(&u16be(data.len()));
    out.extend_from_slice(data);
}

/// ClientHello شبه المتصفحات (TLS 1.3 + 1.2) بأرقام عشوائية — لفحص أول رد بس. [sni] فاضي = من غير server_name.
pub fn client_hello(sni: &str, rng: &mut Rng) -> Vec<u8> {
    hello(sni, &rng.bytes::<32>(), &rng.bytes::<32>(), &rng.bytes::<32>(), &["h2", "http/1.1"])
}

/// نفس الشكل بمفتاح X25519 حقيقي ([key]) — tls13.rs بيكمّل بيه المصافحة
pub fn hello(sni: &str, random: &[u8; 32], session: &[u8; 32], key: &[u8; 32], alpn: &[&str]) -> Vec<u8> {
    let mut body = Vec::with_capacity(512);
    body.extend_from_slice(&[0x03, 0x03]);
    body.extend_from_slice(random);
    body.push(32);
    body.extend_from_slice(session);
    let suites: [u16; 15] = [0x1301, 0x1302, 0x1303, 0xc02b, 0xc02f, 0xc02c, 0xc030, 0xcca9, 0xcca8, 0xc013, 0xc014, 0x009c, 0x009d, 0x002f, 0x0035];
    body.extend_from_slice(&u16be(suites.len() * 2));
    for s in suites { body.extend_from_slice(&s.to_be_bytes()); }
    body.extend_from_slice(&[0x01, 0x00]);

    let mut exts = Vec::with_capacity(256);
    if !sni.is_empty() {
        let n = sni.as_bytes();
        let mut d = Vec::with_capacity(n.len() + 5);
        d.extend_from_slice(&u16be(n.len() + 3));
        d.push(0);
        d.extend_from_slice(&u16be(n.len()));
        d.extend_from_slice(n);
        ext(&mut exts, 0x0000, &d);
    }
    ext(&mut exts, 0x0017, &[]);
    ext(&mut exts, 0xff01, &[0x00]);
    ext(&mut exts, 0x000a, &[0x00, 0x06, 0x00, 0x1d, 0x00, 0x17, 0x00, 0x18]);
    ext(&mut exts, 0x000b, &[0x01, 0x00]);
    ext(&mut exts, 0x0023, &[]);
    let mut names = Vec::new();
    for a in alpn { names.push(a.len() as u8); names.extend_from_slice(a.as_bytes()); }
    ext(&mut exts, 0x0010, &[&u16be(names.len())[..], &names].concat());
    ext(&mut exts, 0x0005, &[0x01, 0x00, 0x00, 0x00, 0x00]);
    ext(&mut exts, 0x000d, &[0x00, 0x10, 0x04, 0x03, 0x08, 0x04, 0x04, 0x01, 0x05, 0x03, 0x08, 0x05, 0x05, 0x01, 0x08, 0x06, 0x06, 0x01]);
    ext(&mut exts, 0x0012, &[]);
    ext(&mut exts, 0x0033, &[&[0x00, 0x24, 0x00, 0x1d, 0x00, 0x20], &key[..]].concat());
    ext(&mut exts, 0x002d, &[0x01, 0x01]);
    ext(&mut exts, 0x002b, &[0x04, 0x03, 0x04, 0x03, 0x03]);
    body.extend_from_slice(&u16be(exts.len()));
    body.extend_from_slice(&exts);

    let mut hs = Vec::with_capacity(body.len() + 4);
    hs.push(0x01);
    hs.extend_from_slice(&[(body.len() >> 16) as u8, (body.len() >> 8) as u8, body.len() as u8]);
    hs.extend_from_slice(&body);
    let mut rec = Vec::with_capacity(hs.len() + 5);
    rec.extend_from_slice(&[0x16, 0x03, 0x01]);
    rec.extend_from_slice(&u16be(hs.len()));
    rec.extend_from_slice(&hs);
    rec
}

pub fn connect_why(e: &std::io::Error) -> &'static str {
    match e.kind() {
        ErrorKind::TimedOut | ErrorKind::WouldBlock => "timeout",
        ErrorKind::ConnectionRefused => "refused",
        ErrorKind::ConnectionReset | ErrorKind::ConnectionAborted => "reset",
        _ => {
            let m = e.to_string().to_lowercase();
            if m.contains("unreachable") || m.contains("no route") { "unreach" } else { "timeout" }
        }
    }
}

/// فحص عنوان واحد: (النتيجة، الزمن بالملّي لأول رد أو لفتح الاتصال)
pub fn probe(addr: SocketAddr, sni: &str, timeout: Duration, rng: &mut Rng) -> (&'static str, Option<u32>) {
    let t = Instant::now();
    let mut s = match TcpStream::connect_timeout(&addr, timeout) {
        Ok(s) => s,
        Err(e) => return (connect_why(&e), None),
    };
    if sni.is_empty() { return ("open", Some(t.elapsed().as_millis() as u32)); }
    let left = timeout.saturating_sub(t.elapsed()).max(Duration::from_millis(300));
    let _ = s.set_read_timeout(Some(left));
    let _ = s.set_write_timeout(Some(left));
    let _ = s.set_nodelay(true);
    let t2 = Instant::now();
    if let Err(e) = s.write_all(&client_hello(sni, rng)) {
        return (if matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock) { "tls_timeout" } else { "tls_reset" }, None);
    }
    let mut hdr = [0u8; 6];
    let mut got = 0usize;
    while got < hdr.len() {
        match s.read(&mut hdr[got..]) {
            Ok(0) => break,
            Ok(n) => got += n,
            Err(e) if e.kind() == ErrorKind::Interrupted => continue,
            Err(e) => {
                if got > 0 { break; }
                return (if matches!(e.kind(), ErrorKind::TimedOut | ErrorKind::WouldBlock) { "tls_timeout" } else { "tls_reset" }, None);
            }
        }
    }
    let ms = Some(t2.elapsed().as_millis() as u32);
    if got == 0 { return ("tls_reset", None); }
    (classify(&hdr[..got]), ms)
}

/// أول بايتات الرد → النتيجة
pub fn classify(b: &[u8]) -> &'static str {
    match b.first() {
        Some(0x16) => "hello",
        Some(0x15) => "alert",
        Some(_) => "other",
        None => "tls_reset",
    }
}

fn resolve(target: &str) -> Option<SocketAddr> {
    let addrs: Vec<SocketAddr> = target.to_socket_addrs().ok()?.collect();
    addrs.iter().find(|a| a.is_ipv4()).or(addrs.first()).copied()
}

pub fn run(args: &[String]) -> i32 {
    let o = Opts::parse(args);
    let sni = o.str("sni", "");
    // --sni-from-host 1 → كل عنوان يستخدم اسمه (الجزء قبل :port) كـSNI.
    // مفيد لـ«مسح الوصول»: نختبر كل نطاق باسمه الحقيقي مرة واحدة بخيوط snscan.
    let sni_from_host = o.u64("sni-from-host", 0) == 1;
    let timeout = Duration::from_millis(o.u64("timeout-ms", 3000).clamp(300, 15_000));
    let threads = o.u64("threads", 32).clamp(1, 128) as usize;
    let targets: Vec<String> = o.rest.iter().map(|t| t.trim().to_string()).filter(|t| t.contains(':')).collect();
    if targets.is_empty() { return 0; }
    let queue = Arc::new(Mutex::new(targets.into_iter().collect::<VecDeque<String>>()));
    let mut hs = Vec::new();
    for _ in 0..threads {
        let q = Arc::clone(&queue);
        let sni = sni.clone();
        hs.push(std::thread::Builder::new().stack_size(256 * 1024).spawn(move || {
            let mut rng = Rng::new();
            while let Some(t) = q.lock().ok().and_then(|mut g| g.pop_front()) {
                let eff_sni = if sni_from_host {
                    t.rsplit_once(':').map(|(h, _)| h.to_string()).unwrap_or_else(|| t.clone())
                } else {
                    sni.clone()
                };
                let (r, ms) = match resolve(&t) {
                    Some(a) => probe(a, &eff_sni, timeout, &mut rng),
                    None => ("dns", None),
                };
                let line = match ms {
                    Some(m) => format!("{{\"target\":\"{}\",\"r\":\"{}\",\"ms\":{}}}", esc(&t), r, m),
                    None => format!("{{\"target\":\"{}\",\"r\":\"{}\"}}", esc(&t), r),
                };
                let out = std::io::stdout();
                let mut l = out.lock();
                let _ = writeln!(l, "{line}");
                let _ = l.flush();
            }
        }));
    }
    for h in hs.into_iter().flatten() { let _ = h.join(); }
    0
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[test]
    fn hello_lengths_are_consistent() {
        let mut r = Rng::with_seed(3);
        let h = client_hello("www.example.com", &mut r);
        assert_eq!(&h[..3], &[0x16, 0x03, 0x01]);
        let rec_len = u16::from_be_bytes([h[3], h[4]]) as usize;
        assert_eq!(rec_len, h.len() - 5);
        assert_eq!(h[5], 0x01);
        let hs_len = ((h[6] as usize) << 16) | ((h[7] as usize) << 8) | h[8] as usize;
        assert_eq!(hs_len, h.len() - 9);
        // الامتدادات: طولها مكتوب صح وبتخلص بالظبط عند آخر الرسالة
        let mut i = 9 + 2 + 32;
        i += 1 + h[i] as usize;
        let cs = u16::from_be_bytes([h[i], h[i + 1]]) as usize; i += 2 + cs;
        i += 1 + h[i] as usize;
        let el = u16::from_be_bytes([h[i], h[i + 1]]) as usize; i += 2;
        assert_eq!(i + el, h.len());
        let mut found_sni = false;
        while i < h.len() {
            let t = u16::from_be_bytes([h[i], h[i + 1]]);
            let l = u16::from_be_bytes([h[i + 2], h[i + 3]]) as usize;
            if t == 0 { found_sni = std::str::from_utf8(&h[i + 9..i + 4 + l]).unwrap() == "www.example.com"; }
            i += 4 + l;
        }
        assert_eq!(i, h.len());
        assert!(found_sni);
        // من غير اسم: مفيش server_name
        let h2 = client_hello("", &mut r);
        assert!(h2.len() < h.len());
    }

    fn serve(reply: Option<Vec<u8>>, close: bool) -> SocketAddr {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let a = l.local_addr().unwrap();
        std::thread::spawn(move || {
            if let Ok((mut s, _)) = l.accept() {
                let mut b = [0u8; 2048];
                let _ = s.read(&mut b);
                if let Some(r) = reply { let _ = s.write_all(&r); }
                if close { drop(s); } else { std::thread::sleep(Duration::from_millis(1500)); }
            }
        });
        a
    }

    #[test]
    fn classifies_server_replies() {
        let mut r = Rng::with_seed(1);
        let t = Duration::from_millis(600);
        assert_eq!(probe(serve(Some(vec![0x16, 0x03, 0x03, 0x00, 0x04, 0x02]), false), "x.com", t, &mut r).0, "hello");
        assert_eq!(probe(serve(Some(vec![0x15, 0x03, 0x03, 0x00, 0x02, 0x02, 0x70]), false), "x.com", t, &mut r).0, "alert");
        assert_eq!(probe(serve(Some(b"HTTP/1.1 302 Found\r\n".to_vec()), false), "x.com", t, &mut r).0, "other");
        assert_eq!(probe(serve(None, true), "x.com", t, &mut r).0, "tls_reset");
        assert_eq!(probe(serve(None, false), "x.com", t, &mut r).0, "tls_timeout");
        assert_eq!(probe(serve(None, false), "", t, &mut r).0, "open");
        let closed = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap();
        assert_eq!(probe(closed, "x.com", t, &mut r).0, "refused");
    }
}
