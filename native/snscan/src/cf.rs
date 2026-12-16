//! `snscan cf`: أسرع عناوين Cloudflare على منفذ معيّن (زمن فتح اتصال TCP) — بدل CloudflareSpeedTest.
//!
//!   snscan cf --port 443 --cidr 104.16.0.0/13 [--cidr ...] [--per24 1] [--pings 2] [--threads 64]
//!             [--timeout-ms 1000] [--max-ms 800] [--max-loss 0.5] [--enough 64] [--limit 30] [--deadline-s 100]
//!
//! عيّنة عشوائية (عنوان من كل /24) متلخبطة بين كل النطاقات، فأول النتايج بتيجي من نطاقات مختلفة.
//! بيقف لما يلاقي [enough] عنوان كويس أو المهلة تخلص. الخرج: سطر JSON لكل عنوان (الأسرع الأول)، وآخر سطر:
//!   {"done":true,"tested":N,"good":M,"stopped":"enough"|"deadline"|"all"}

use crate::util::{parse_cidr, sample, v4_str, Opts, Rng};
use std::io::Write;
use std::net::{IpAddr, Ipv4Addr, SocketAddr, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

#[derive(Clone, Debug)]
pub struct Hit {
    pub ip: u32,
    pub ms: u32,
    pub loss: f64,
}

/// [pings] محاولة فتح اتصال: (متوسط الزمن بالملّي للي نجح، نسبة الفشل)
pub fn ping(ip: u32, port: u16, pings: u32, timeout: Duration) -> (Option<u32>, f64) {
    let addr = SocketAddr::new(IpAddr::V4(Ipv4Addr::from(ip)), port);
    let mut ok = 0u32;
    let mut total = 0u128;
    for _ in 0..pings {
        let t = Instant::now();
        if let Ok(s) = TcpStream::connect_timeout(&addr, timeout) {
            total += t.elapsed().as_millis();
            ok += 1;
            drop(s);
        }
    }
    let loss = if pings == 0 { 1.0 } else { 1.0 - ok as f64 / pings as f64 };
    let avg = if ok > 0 { Some((total / ok as u128) as u32) } else { None };
    (avg, loss)
}

pub struct Cfg {
    pub port: u16,
    pub pings: u32,
    pub threads: usize,
    pub timeout: Duration,
    pub max_ms: u32,
    pub max_loss: f64,
    pub enough: usize,
    pub deadline: Duration,
}

/// بيفحص [ips] ويرجّع (الكويسين مترتّبين، عدد اللي اتفحص، سبب الوقوف)
pub fn scan(ips: Vec<u32>, c: &Cfg) -> (Vec<Hit>, usize, &'static str) {
    let ips = Arc::new(ips);
    let next = Arc::new(AtomicUsize::new(0));
    let tested = Arc::new(AtomicUsize::new(0));
    let stop = Arc::new(AtomicBool::new(false));
    let hits = Arc::new(Mutex::new(Vec::<Hit>::new()));
    let end = Instant::now() + c.deadline;
    let mut hs = Vec::new();
    for _ in 0..c.threads.max(1) {
        let (ips, next, tested, stop, hits) = (ips.clone(), next.clone(), tested.clone(), stop.clone(), hits.clone());
        let (port, pings, timeout, max_ms, max_loss, enough) = (c.port, c.pings, c.timeout, c.max_ms, c.max_loss, c.enough);
        let h = std::thread::Builder::new().stack_size(128 * 1024).spawn(move || loop {
            if stop.load(Ordering::Relaxed) || Instant::now() >= end { break; }
            let i = next.fetch_add(1, Ordering::Relaxed);
            if i >= ips.len() { break; }
            let ip = ips[i];
            let (avg, loss) = ping(ip, port, pings, timeout);
            tested.fetch_add(1, Ordering::Relaxed);
            if let Some(ms) = avg {
                if ms <= max_ms && loss <= max_loss {
                    if let Ok(mut g) = hits.lock() {
                        g.push(Hit { ip, ms, loss });
                        if g.len() >= enough { stop.store(true, Ordering::Relaxed); }
                    }
                }
            }
        });
        if let Ok(h) = h { hs.push(h); }
    }
    for h in hs { let _ = h.join(); }
    let n = tested.load(Ordering::Relaxed);
    let mut out = hits.lock().map(|g| g.clone()).unwrap_or_default();
    out.sort_by(|a, b| a.loss.partial_cmp(&b.loss).unwrap_or(std::cmp::Ordering::Equal).then(a.ms.cmp(&b.ms)));
    let why = if stop.load(Ordering::Relaxed) { "enough" } else if n >= ips.len() { "all" } else { "deadline" };
    (out, n, why)
}

pub fn run(args: &[String]) -> i32 {
    let o = Opts::parse(args);
    let cidrs: Vec<(u32, u8)> = o.all("cidr").iter().filter_map(|s| parse_cidr(s)).collect();
    if cidrs.is_empty() { eprintln!("no --cidr"); return 2; }
    let c = Cfg {
        port: o.u64("port", 443).clamp(1, 65535) as u16,
        pings: o.u64("pings", 2).clamp(1, 10) as u32,
        threads: o.u64("threads", 64).clamp(1, 128) as usize,
        timeout: Duration::from_millis(o.u64("timeout-ms", 1000).clamp(100, 10_000)),
        max_ms: o.u64("max-ms", 800).min(10_000) as u32,
        max_loss: o.f64("max-loss", 0.5).clamp(0.0, 1.0),
        enough: o.u64("enough", 64).max(1) as usize,
        deadline: Duration::from_secs(o.u64("deadline-s", 100).clamp(5, 600)),
    };
    let limit = o.u64("limit", 30) as usize;
    let mut rng = Rng::new();
    let ips = sample(&cidrs, o.u64("per24", 1).clamp(1, 16), &mut rng);
    let total = ips.len();
    let (hits, tested, why) = scan(ips, &c);
    let out = std::io::stdout();
    let mut l = out.lock();
    for h in hits.iter().take(limit) {
        let _ = writeln!(l, "{{\"ip\":\"{}\",\"ms\":{},\"loss\":{:.2}}}", v4_str(h.ip), h.ms, h.loss);
    }
    let _ = writeln!(l, "{{\"done\":true,\"total\":{},\"tested\":{},\"good\":{},\"stopped\":\"{}\"}}", total, tested, hits.len(), why);
    let _ = l.flush();
    0
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::net::TcpListener;

    fn cfg(enough: usize) -> Cfg {
        Cfg { port: 0, pings: 2, threads: 8, timeout: Duration::from_millis(300), max_ms: 800, max_loss: 0.5,
              enough, deadline: Duration::from_secs(10) }
    }

    #[test]
    fn finds_open_and_skips_closed() {
        // منفذ مفتوح على 127.0.0.1، ومنفذ تاني مقفول
        let l = TcpListener::bind("127.0.0.1:0").unwrap();
        let port = l.local_addr().unwrap().port();
        std::thread::spawn(move || { for s in l.incoming() { drop(s); } });
        let mut c = cfg(10);
        c.port = port;
        let lo = crate::util::parse_v4("127.0.0.1").unwrap();
        let (hits, tested, why) = scan(vec![lo], &c);
        assert_eq!(tested, 1);
        assert_eq!(hits.len(), 1);
        assert_eq!(hits[0].loss, 0.0);
        assert_eq!(why, "all");

        let closed = TcpListener::bind("127.0.0.1:0").unwrap();
        let cport = closed.local_addr().unwrap().port();
        drop(closed);
        c.port = cport;
        let (hits, _, _) = scan(vec![lo], &c);
        assert!(hits.is_empty());
    }

    #[test]
    fn stops_when_enough() {
        let l = TcpListener::bind("0.0.0.0:0").unwrap();
        let port = l.local_addr().unwrap().port();
        std::thread::spawn(move || { for s in l.incoming() { drop(s); } });
        let mut c = cfg(3);
        c.port = port;
        c.threads = 1;
        // 127.0.0.x كلهم loopback — المستمع على 0.0.0.0 بيرد عليهم
        let ips: Vec<u32> = (1..=20).map(|x| crate::util::parse_v4(&format!("127.0.0.{x}")).unwrap()).collect();
        let (hits, tested, why) = scan(ips, &c);
        assert_eq!(why, "enough");
        assert_eq!(hits.len(), 3);
        assert!(tested < 20);
    }
}
