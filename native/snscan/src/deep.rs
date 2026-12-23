//! `snscan cfdeep` (2.99.52): عنوان Cloudflare شغّال **لحد الخادم** مش بس بيفتح TCP. كل عنوان في اتصال واحد:
//! TCP ← TLS 1.3 باسمنا مع التأكد من الشهادة ← طلب WebSocket على مسارنا (101 من الخادم) ← يفضل مفتوح شوية بـ ping.
//!
//!   snscan cfdeep --host H [--sni S] [--path P] [--kind ws|up|http|edge] [--plain 1] [--ca FILE] [--rate 40] [--conc 32]
//!                 [--tcp-ms 1300] [--tls-ms 2500] [--http-ms 3500] [--hold-ms 2000] [--echo-kb 0] [--frag 0]
//!                 [--want 3] [--max-kb 600] [--max-ms 30000] [--stdin 1] [ip:port ...]
//!
//! الأنواع: ws قناة WebSocket · up = HTTPUpgrade (101 من غير إطارات، فالملاحظة صامتة) · http = XHTTP (أي رد من الخادم) ·
//! edge = Cloudflare نفسها بس (/cdn-cgi/trace).
//! [--stdin 1]: العناوين بتيجي سطر سطر والتطبيق بيختار الجاي على حسب النتايج (CfDeep.kt). المسار ممكن ييجي من
//! SNSCAN_PATH عشان مايظهرش في سطر الأوامر. [--rate] = اتصالات جديدة في الثانية بالكتير.
//!
//! الخرج: سطر JSON لكل عنوان — [s] المرحلة اللي وقف عندها، و[r] السبب، و[b] بايتات تقريبية (بترويسات TCP/IP):
//!   {"t":"ip:port","s":"tcp","r":"timeout|refused|reset|unreach","ms":N,"b":N}
//!   {"t":…,"s":"tls","r":"timeout|reset|closed|stall|not_tls|cert|alert|tls12|bad","got":N,…}
//!   {"t":…,"s":"http","r":"timeout|reset|closed|stall|<كود الرد>",…}
//!   {"t":…,"s":"pass",…}  عدّى كل المراحل ولسه تحت الملاحظة (مش آخر سطر للعنوان)
//!   {"t":…,"s":"hold","r":"timeout|reset|closed|stall","got":N,…}  اتفتح وبعدين وقف
//!   {"t":…,"s":"ok","tcp":N,"tls":N,"http":N,"ms":N,"rtt":N,"kbps":N,"colo":"CAI","b":N}
//! وآخر سطر: {"done":true,"tried":N,"tcp":N,"tls":N,"pass":N,"good":N,"b":N,"ms":N,"roots":N,"stopped":"want|bytes|time|all"}

use crate::cert::Roots;
use crate::tls::connect_why;
use crate::tls13::{Fail, Tls};
use crate::util::{esc, parse_v4, Opts, Rng};
use std::collections::VecDeque;
use std::io::{BufRead, ErrorKind, Read, Write};
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering::Relaxed};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Kind { Ws, Up, Http, Edge }

pub struct Cfg {
    pub host: String,
    pub sni: String,
    pub path: String,
    pub kind: Kind,
    pub plain: bool,
    pub tcp: Duration,
    pub tls: Duration,
    pub http: Duration,
    pub hold: Duration,
    pub echo: usize,
    pub frag: usize,
    pub roots: Arc<Roots>,
}

/// آخر نتيجة لعنوان: المرحلة والسبب (r فاضي = نجح)
#[derive(Debug, Default, Clone)]
pub struct Res {
    pub stage: &'static str,
    pub why: String,
    pub tcp: u32,
    pub tls: u32,
    pub http: u32,
    pub ms: u32,
    pub rtt: u32,
    pub kbps: u32,
    pub got: usize,
    pub colo: String,
    pub bytes: u64,
}

impl Res {
    pub fn json(&self, target: &str) -> String {
        let mut s = format!("{{\"t\":\"{}\",\"s\":\"{}\"", esc(target), self.stage);
        if !self.why.is_empty() { s += &format!(",\"r\":\"{}\"", esc(&self.why)); }
        for (k, v) in [("tcp", self.tcp), ("tls", self.tls), ("http", self.http), ("rtt", self.rtt), ("kbps", self.kbps), ("got", self.got as u32)] {
            if v > 0 { s += &format!(",\"{k}\":{v}"); }
        }
        if !self.colo.is_empty() { s += &format!(",\"colo\":\"{}\"", esc(&self.colo)); }
        s + &format!(",\"ms\":{},\"b\":{}}}", self.ms, self.bytes)
    }
}

/// اتصال بيعدّ بايتاته: كل حزمة عليها 52 بايت ترويسة، والتأكيد حزمة لكل اتنين
struct Conn<'a> { s: TcpStream, tls: Option<Tls>, data: Vec<u8>, bytes: u64, down: usize, total: &'a AtomicU64 }

impl Conn<'_> {
    fn count(&mut self, n: u64) { self.bytes += n; self.total.fetch_add(n, Relaxed); }

    fn flush(&mut self, frag: usize) -> std::io::Result<()> {
        let Some(t) = self.tls.as_mut() else { return Ok(()) };
        let b = std::mem::take(&mut t.out);
        if b.is_empty() { return Ok(()); }
        for (i, p) in split(b, frag).iter().enumerate() {
            if i > 0 { std::thread::sleep(Duration::from_millis(10)); }
            self.s.write_all(p)?;
            self.count(p.len() as u64 + 52 * p.len().div_ceil(1360) as u64);
        }
        Ok(())
    }

    fn send(&mut self, b: &[u8]) -> Result<(), &'static str> {
        let r = match self.tls.as_mut() {
            Some(t) => { t.send(b); self.flush(0) }
            None => { self.count(b.len() as u64 + 52); self.s.write_all(b) }
        };
        r.map_err(|e| io_why(&e))
    }

    /// بيقرا لحد ما [done] تقول كفاية أو [end] ييجي
    fn until(&mut self, end: Instant, done: impl Fn(&Self) -> bool) -> Result<(), String> {
        let mut buf = [0u8; 8192];
        while !done(self) {
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() { return Err("timeout".into()); }
            let _ = self.s.set_read_timeout(Some(left));
            let n = match self.s.read(&mut buf) {
                Ok(0) => return Err("closed".into()),
                Ok(n) => n,
                Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                Err(e) => return Err(io_why(&e).into()),
            };
            self.down += n;
            self.count(n as u64 + 78 * n.div_ceil(1360) as u64);
            match self.tls.as_mut() {
                Some(t) => {
                    t.feed(&buf[..n]).map_err(|f| tls_why(&f))?;
                    self.data.append(&mut t.plain);
                    if t.closed { return Err("closed".into()); }
                }
                None => self.data.extend_from_slice(&buf[..n]),
            }
            if self.data.len() > 256 * 1024 { return Err("bad: flood".into()); }   // وسيط بيبعت من غير نهاية
        }
        Ok(())
    }
}

fn io_why(e: &std::io::Error) -> &'static str {
    match e.kind() {
        ErrorKind::TimedOut | ErrorKind::WouldBlock => "timeout",
        _ => "reset",
    }
}

fn tls_why(f: &Fail) -> String {
    match f {
        Fail::Alert(a) => format!("alert {a}"),
        Fail::NotTls => "not_tls".into(),
        Fail::Old => "tls12".into(),
        Fail::Cert(w) => format!("cert: {w}"),
        Fail::Proto(w) => format!("bad: {w}"),
    }
}

/// [frag] > 0: رسالة ClientHello بتتقسّم على سجلات TLS بالطول ده، وكل سجل في حزمة لوحده (زي fragment بتاع Xray)
fn split(b: Vec<u8>, frag: usize) -> Vec<Vec<u8>> {
    if frag == 0 || b.first() != Some(&0x16) { return vec![b]; }
    b[5..].chunks(frag).map(|c| [&[0x16, 3, 1, (c.len() >> 8) as u8, c.len() as u8], c].concat()).collect()
}

pub fn b64(b: &[u8]) -> String {
    const T: &[u8; 64] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    b.chunks(3).flat_map(|c| {
        let n = c.iter().fold(0u32, |a, x| (a << 8) | *x as u32) << (8 * (3 - c.len()));
        (0..4).map(move |i| if i <= c.len() { T[(n >> (18 - 6 * i)) as usize & 63] as char } else { '=' })
    }).collect()
}

fn request(c: &Cfg, rng: &mut Rng) -> Vec<u8> {
    let ua = "User-Agent: Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Mobile Safari/537.36\r\n";
    match c.kind {
        Kind::Ws | Kind::Up => format!("GET {} HTTP/1.1\r\nHost: {}\r\nConnection: Upgrade\r\nUpgrade: websocket\r\n{ua}Sec-WebSocket-Version: 13\r\nSec-WebSocket-Key: {}\r\n\r\n",
                            c.path, c.host, b64(&rng.bytes::<16>())),
        Kind::Http => format!("GET {} HTTP/1.1\r\nHost: {}\r\n{ua}\r\n", c.path, c.host),
        Kind::Edge => format!("GET /cdn-cgi/trace HTTP/1.1\r\nHost: {}\r\n{ua}\r\n", c.host),
    }.into_bytes()
}

/// (كود الرد، مركز بيانات Cloudflare، طول الترويسات)
pub fn status(b: &[u8]) -> Option<(u16, String, usize)> {
    let n = b.windows(4).position(|w| w == b"\r\n\r\n")? + 4;
    let head = String::from_utf8_lossy(&b[..n]);
    let code = head.split(' ').nth(1).and_then(|x| x.get(..3)).and_then(|x| x.parse().ok()).unwrap_or(0);
    let colo = head.lines().find_map(|l| {
        let (k, v) = l.split_once(':')?;
        if !k.eq_ignore_ascii_case("cf-ray") { return None; }
        v.rsplit_once('-').map(|(_, c)| c.trim().chars().take(4).collect::<String>())
    }).unwrap_or_default();
    Some((code, colo, n))
}

/// إطار ping من العميل (بقناع)، وحجم الحمولة لحد 125
fn ping(payload: &[u8], mask: [u8; 4]) -> Vec<u8> {
    let mut f = vec![0x89, 0x80 | payload.len() as u8];
    f.extend_from_slice(&mask);
    f.extend(payload.iter().enumerate().map(|(i, x)| x ^ mask[i % 4]));
    f
}

/// كام pong في [b] (بيعدّي أي إطار تاني) — None = الخادم قفل القناة
fn pongs(b: &[u8]) -> Option<usize> {
    let (mut i, mut n) = (0, 0);
    while i + 2 <= b.len() {
        let l = b[i + 1] as usize & 0x7F;
        let (h, l) = match l {
            126 => if i + 4 > b.len() { break } else { (4, u16::from_be_bytes([b[i + 2], b[i + 3]]) as usize) },
            127 => return None,
            l => (2, l),
        };
        if i + h + l > b.len() { break; }
        match b[i] & 0x0F { 0xA => n += 1, 0x8 => return None, _ => {} }
        i += h + l;
    }
    Some(n)
}

/// عنوان واحد لحد الآخر. [passed] بتتنادى أول ما يعدّي كل المراحل، قبل الملاحظة
pub fn probe(addr: SocketAddr, c: &Cfg, total: &AtomicU64, rng: &mut Rng, passed: &dyn Fn(&Res)) -> Res {
    let t0 = Instant::now();
    let ms = |t: Instant| (t.elapsed().as_millis() as u32).max(1);
    let mut r = Res { stage: "tcp", ..Default::default() };
    let s = match TcpStream::connect_timeout(&addr, c.tcp) {
        Ok(s) => s,
        Err(e) => {
            r.why = connect_why(&e).into();
            r.ms = ms(t0);
            r.bytes = 60 * (1 + (r.ms as u64) / 1000);   // SYN وإعادته كل ثانية
            total.fetch_add(r.bytes, Relaxed);
            return r;
        }
    };
    r.tcp = ms(t0);
    let _ = s.set_nodelay(true);
    let _ = s.set_write_timeout(Some(c.http));
    let mut k = Conn { s, tls: None, data: Vec::new(), bytes: 0, down: 0, total };
    k.count(172 + 208);   // فتح الاتصال وقفله
    let e = run_stages(&mut k, c, rng, &mut r, passed, t0).err();
    r.ms = ms(t0);
    r.bytes = k.bytes;
    if let Some(w) = e {
        // وصل كلام وبعدين سكت ← «وقف بعد N بايت»، مش «مفيش رد»
        r.why = if w == "timeout" && r.got > 0 { "stall".into() } else { w };
    } else { r.stage = "ok"; }
    r
}

fn run_stages(k: &mut Conn, c: &Cfg, rng: &mut Rng, r: &mut Res, passed: &dyn Fn(&Res), t0: Instant) -> Result<(), String> {
    let ms = |t: Instant| (t.elapsed().as_millis() as u32).max(1);
    if !c.plain {
        r.stage = "tls";
        let t = Instant::now();
        k.tls = Some(Tls::new(&c.sni, Arc::clone(&c.roots), rng));
        k.flush(c.frag).map_err(|e| io_why(&e))?;
        let x = k.until(t + c.tls, |k| k.tls.as_ref().is_some_and(|t| t.ready()));
        r.got = k.down;
        x?;
        r.tls = ms(t);   // آخر رسالة في المصافحة بتخرج مع الطلب في نفس الحزمة
    }
    r.stage = "http";
    let (t, d0) = (Instant::now(), k.down);
    k.send(&request(c, rng))?;
    let x = k.until(t + c.http, |k| status(&k.data).is_some());
    r.got = k.down - d0;
    x?;
    let (code, colo, n) = status(&k.data).unwrap_or_default();
    r.http = ms(t);
    r.colo = colo;
    r.got = 0;
    let ok = match c.kind { Kind::Ws | Kind::Up => code == 101, Kind::Http => matches!(code, 200..=299 | 400 | 404), Kind::Edge => code == 200 };
    if !ok { return Err(code.to_string()); }
    k.data.drain(..n);
    r.stage = "pass";
    r.ms = ms(t0);
    r.bytes = k.bytes;
    if c.hold.is_zero() && c.echo == 0 { return Ok(()); }
    passed(r);
    r.stage = "hold";
    hold(k, c, rng, r)
}

/// الاتصال يفضل مفتوح: ping كل حوالي نص ثانية ونستنى رده، وبعدين (لو اتطلب) دفعة بحجم [Cfg::echo] رايح جاي
fn hold(k: &mut Conn, c: &Cfg, rng: &mut Rng, r: &mut Res) -> Result<(), String> {
    let end = Instant::now() + c.hold;
    let start = k.down;
    let mut rtts = Vec::new();
    let mut sent = 0;
    if c.kind == Kind::Up {   // أي بايت هنا بيتحسب بيانات للنفق، فبنستنى ساكتين: المهم مايتقفلش
        return match k.until(end, |_| false) { Err(w) if w == "timeout" => Ok(()), x => x };
    }
    while Instant::now() < end || rtts.is_empty() {
        let t = Instant::now();
        if c.kind == Kind::Ws {
            k.send(&ping(&rng.bytes::<4>(), rng.bytes()))?;
            sent += 1;
            let x = k.until(t + c.http, |k| pongs(&k.data).is_none_or(|n| n >= sent));
            r.got = k.down - start;
            x?;
            if pongs(&k.data).is_none() { return Err("closed".into()); }
        } else {
            // طلب تاني على نفس الاتصال
            k.data.clear();
            k.send(&request(c, rng))?;
            let x = k.until(t + c.http, |k| k.data.windows(7).any(|w| w == b"HTTP/1."));
            r.got = k.down - start;
            x?;
        }
        rtts.push(t.elapsed().as_millis() as u32);
        std::thread::sleep(Duration::from_millis(600).min(end.saturating_duration_since(Instant::now())));
    }
    rtts.sort_unstable();
    r.rtt = rtts[rtts.len() / 2].max(1);
    if c.echo > 0 && c.kind == Kind::Ws {
        let n = c.echo.div_ceil(125);
        let mut b = Vec::with_capacity(n * 131);
        for _ in 0..n { b.extend(ping(&rng.bytes::<125>(), rng.bytes())); }
        let t = Instant::now();
        k.send(&b)?;
        let x = k.until(t + c.http, |k| pongs(&k.data).is_none_or(|x| x >= sent + n));
        r.got = k.down - start;
        x?;
        if pongs(&k.data).is_none() { return Err("closed".into()); }
        r.kbps = (c.echo as u64 * 8 / (t.elapsed().as_millis() as u64).max(1)) as u32;
    }
    r.got = 0;
    Ok(())
}

fn target(s: &str) -> Option<SocketAddr> {
    let (ip, port) = s.trim().rsplit_once(':')?;
    Some(SocketAddr::new(IpAddr::V4(Ipv4Addr::from(parse_v4(ip)?)), port.parse().ok()?))
}

struct Shared { active: AtomicUsize, holding: AtomicUsize, good: AtomicUsize, tried: AtomicUsize, tcp: AtomicUsize, tls: AtomicUsize, pass: AtomicUsize, bytes: AtomicU64 }

fn say(l: &str) {
    let mut o = std::io::stdout().lock();
    let _ = writeln!(o, "{l}");
    let _ = o.flush();
}

pub fn run(args: &[String]) -> i32 {
    let o = Opts::parse(args);
    let host = o.str("host", "");
    if host.is_empty() { eprintln!("no --host"); return 2; }
    let dur = |k: &str, def: u64, max: u64| Duration::from_millis(o.u64(k, def).min(max));
    let path = o.str("path", &std::env::var("SNSCAN_PATH").unwrap_or_else(|_| "/".into()));
    let c = Arc::new(Cfg {
        sni: o.str("sni", &host),
        path: if path.starts_with('/') { path } else { format!("/{path}") },
        host,
        kind: match o.str("kind", "ws").as_str() { "up" => Kind::Up, "http" => Kind::Http, "edge" => Kind::Edge, _ => Kind::Ws },
        plain: o.u64("plain", 0) == 1,
        tcp: dur("tcp-ms", 1300, 10_000).max(Duration::from_millis(100)),
        tls: dur("tls-ms", 2500, 15_000).max(Duration::from_millis(100)),
        http: dur("http-ms", 3500, 15_000).max(Duration::from_millis(100)),
        hold: dur("hold-ms", 2000, 60_000),
        echo: o.u64("echo-kb", 0).min(256) as usize * 1024,
        frag: o.u64("frag", 0).min(1000) as usize,
        roots: Arc::new(if o.u64("plain", 0) == 1 { Roots::none() } else { Roots::load(&o.all("ca")) }),
    });
    let conc = o.u64("conc", 32).clamp(1, 256) as usize;
    let gap = Duration::from_micros(1_000_000 / o.u64("rate", 40).clamp(1, 1000));
    let want = o.u64("want", 3).max(1) as usize;
    let max_bytes = o.u64("max-kb", 600).max(1) * 1024;
    let t0 = Instant::now();
    let end = t0 + dur("max-ms", 30_000, 600_000);

    let queue = Arc::new(Mutex::new(o.rest.iter().cloned().collect::<VecDeque<String>>()));
    let more = Arc::new(AtomicBool::new(o.u64("stdin", 0) == 1));
    if more.load(Relaxed) {
        let (q, more) = (Arc::clone(&queue), Arc::clone(&more));
        std::thread::spawn(move || {
            for l in std::io::stdin().lock().lines().map_while(Result::ok) {
                if let Ok(mut q) = q.lock() { q.push_back(l); }
            }
            more.store(false, Relaxed);
        });
    }
    let sh = Arc::new(Shared { active: 0.into(), holding: 0.into(), good: 0.into(), tried: 0.into(), tcp: 0.into(), tls: 0.into(), pass: 0.into(), bytes: 0.into() });
    let mut next = Instant::now();
    let why = loop {
        let now = Instant::now();
        if sh.good.load(Relaxed) >= want { break "want"; }
        if sh.bytes.load(Relaxed) >= max_bytes { break "bytes"; }
        if now >= end { break "time"; }
        let tick = Duration::from_millis(2);
        // فيه كفاية تحت الملاحظة ← مانفتحش جديد إلا لو حد منهم وقع
        if sh.good.load(Relaxed) + sh.holding.load(Relaxed) >= want || sh.active.load(Relaxed) >= conc || now < next { std::thread::sleep(tick); continue; }
        let ended = !more.load(Relaxed);   // قبل القراية: آخر سطر ممكن يوصل مع النهاية
        let Some(t) = queue.lock().ok().and_then(|mut q| q.pop_front()) else {
            if ended && sh.active.load(Relaxed) == 0 { break "all"; }
            std::thread::sleep(tick);
            continue;
        };
        let Some(addr) = target(&t) else { continue };
        next = now.max(next + gap);
        sh.active.fetch_add(1, Relaxed);
        sh.tried.fetch_add(1, Relaxed);
        let (c, s) = (Arc::clone(&c), Arc::clone(&sh));
        let th = std::thread::Builder::new().stack_size(512 * 1024).spawn(move || {
            let mut rng = Rng::new();
            let held = AtomicBool::new(false);
            let r = probe(addr, &c, &s.bytes, &mut rng, &|r| { held.store(true, Relaxed); s.holding.fetch_add(1, Relaxed); s.pass.fetch_add(1, Relaxed); say(&r.json(&t)); });
            if r.tcp > 0 { s.tcp.fetch_add(1, Relaxed); }
            if r.tls > 0 { s.tls.fetch_add(1, Relaxed); }
            say(&r.json(&t));
            if r.stage == "ok" {
                s.good.fetch_add(1, Relaxed);
                if !held.load(Relaxed) { s.pass.fetch_add(1, Relaxed); }
            }
            if held.load(Relaxed) { s.holding.fetch_sub(1, Relaxed); }
            s.active.fetch_sub(1, Relaxed);
        });
        if th.is_err() { sh.active.fetch_sub(1, Relaxed); }
    };
    let n = |a: &AtomicUsize| a.load(Relaxed);
    say(&format!("{{\"done\":true,\"tried\":{},\"tcp\":{},\"tls\":{},\"pass\":{},\"good\":{},\"b\":{},\"ms\":{},\"roots\":{},\"stopped\":\"{why}\"}}",
        n(&sh.tried), n(&sh.tcp), n(&sh.tls), n(&sh.pass), n(&sh.good), sh.bytes.load(Relaxed), t0.elapsed().as_millis(), c.roots.len()));
    0
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    #[test]
    fn small_parsers() {
        assert_eq!(b64(b"the sample nonce"), "dGhlIHNhbXBsZSBub25jZQ==");
        assert_eq!((b64(b"a"), b64(b"ab"), b64(b"abc")), ("YQ==".into(), "YWI=".into(), "YWJj".into()));
        let r = b"HTTP/1.1 101 Switching Protocols\r\nServer: cloudflare\r\nCF-RAY: 8f1a2b3c4d5e6f70-CAI\r\n\r\nxx";
        assert_eq!(status(r), Some((101, "CAI".into(), r.len() - 2)));
        assert_eq!(status(&r[..40]), None);
        assert_eq!(status(b"HTTP/1.1 521 \r\n\r\n").map(|x| (x.0, x.1)), Some((521, String::new())));
        let f = ping(&[1, 2, 3, 4, 5], [9, 8, 7, 6]);
        assert_eq!(f, [0x89, 0x85, 9, 8, 7, 6, 1 ^ 9, 2 ^ 8, 3 ^ 7, 4 ^ 6, 5 ^ 9]);
        assert_eq!(pongs(&[0x8A, 1, 7, 0x82, 2, 0, 0, 0x8A, 0, 0x8A]), Some(2));
        assert_eq!(pongs(&[0x8A, 0, 0x88, 0]), None);
        assert_eq!(target("104.16.0.9:2053"), Some("104.16.0.9:2053".parse().unwrap()));
        assert_eq!(target("example.com:443"), None);
    }

    #[test]
    fn hello_is_split_into_whole_records() {
        let h = crate::tls::client_hello("a.example", &mut Rng::with_seed(1));
        let p = split(h.clone(), 60);
        assert!(p.len() > 4 && p.iter().all(|r| r[0] == 0x16 && r.len() == 5 + u16::from_be_bytes([r[3], r[4]]) as usize));
        assert_eq!(p.iter().flat_map(|r| r[5..].to_vec()).collect::<Vec<_>>(), h[5..]);
        assert_eq!(split(h.clone(), 0), vec![h]);
    }

    /// خادم WebSocket من غير TLS: [answer] رد الطلب، و[pong] = بيرد على الـ ping
    fn ws(answer: &'static [u8], pong: bool) -> SocketAddr {
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let a = l.local_addr().unwrap();
        std::thread::spawn(move || for s in l.incoming().flatten() {
            std::thread::spawn(move || {
                let (mut s, mut b) = (s, [0u8; 4096]);
                let _ = s.read(&mut b);
                let _ = s.write_all(answer);
                while let Ok(n) = s.read(&mut b) {
                    if n == 0 { break; }
                    let mut i = 0;
                    while pong && i + 6 <= n { let l = (b[i + 1] & 127) as usize; let _ = s.write_all(&[&[0x8A, l as u8], &vec![0u8; l][..]].concat()); i += 6 + l; }
                }
            });
        });
        a
    }

    fn cfg(kind: Kind) -> Cfg {
        let d = Duration::from_millis;
        Cfg { host: "h".into(), sni: "h".into(), path: "/p".into(), kind, plain: true, tcp: d(400), tls: d(400), http: d(400), hold: d(300), echo: 1000, frag: 0, roots: Arc::new(Roots::none()) }
    }

    #[test]
    fn every_failure_has_its_own_stage() {
        const OK: &[u8] = b"HTTP/1.1 101 Switching Protocols\r\nCF-RAY: 1-CAI\r\n\r\n";
        let go = |a: SocketAddr, c: &Cfg| {
            let (n, seen) = (AtomicU64::new(0), AtomicUsize::new(0));
            let r = probe(a, c, &n, &mut Rng::new(), &|_| { seen.fetch_add(1, Relaxed); });
            assert_eq!(n.load(Relaxed), r.bytes);
            (r.stage, r.why, seen.load(Relaxed))
        };
        let c = cfg(Kind::Ws);
        assert_eq!(go(ws(OK, true), &c), ("ok", String::new(), 1));
        assert_eq!(go(ws(OK, false), &c), ("hold", "timeout".into(), 1));
        assert_eq!(go(ws(OK, false), &cfg(Kind::Up)), ("ok", String::new(), 1));
        assert_eq!(go(ws(b"HTTP/1.1 403 Forbidden\r\n\r\n", true), &c), ("http", "403".into(), 0));
        assert_eq!(go(ws(b"HTTP/1.1 10", true), &c), ("http", "stall".into(), 0));
        assert_eq!(go(ws(b"HTTP/1.1 404 Not Found\r\n\r\n", true), &cfg(Kind::Http)).0, "hold");   // الطلب التاني مالوش رد هنا
        let shut = TcpListener::bind("127.0.0.1:0").unwrap().local_addr().unwrap();
        assert_eq!(go(shut, &c), ("tcp", "refused".into(), 0));
        let tls = Cfg { plain: false, ..cfg(Kind::Ws) };
        assert_eq!(go(ws(b"HTTP/1.1 302 Found\r\n\r\n", true), &tls), ("tls", "not_tls".into(), 0));
    }
}
