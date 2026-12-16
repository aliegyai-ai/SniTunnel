//! `snscan quic`: هل منفذ UDP بيرد على QUIC؟ — من غير تشفير: بنبعت حزمة QUIC بإصدار مش معروف (1200 بايت)،
//! وأي خادم QUIC (زي Hysteria2) لازم يرد بـ «Version Negotiation». ده بيقول إن UDP رايح وراجع على المنفذ ده
//! قبل ما نشغّل المحرّك الكامل (حوالي 60 كيلو للتجربة).
//!
//!   snscan quic [--timeout-ms 2500] [--tries 2] [--threads 16] host:port...
//!
//! سطر JSON لكل عنوان: {"target":"h:p","r":"vn"|"data"|"refused"|"timeout"|"dns","ms":N}
//!   vn       ردّ Version Negotiation — QUIC شغّال على المنفذ
//!   data     ردّ بحاجة تانية — UDP بيرجع، بس مش QUIC عادي
//!   refused  المنفذ مقفول (رسالة ICMP)
//!   timeout  مفيش رد (UDP مقفول في السكة، أو الخادم مابيردّش)

use crate::util::{esc, Opts, Rng};
use std::collections::VecDeque;
use std::io::{ErrorKind, Write};
use std::net::{SocketAddr, ToSocketAddrs, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// إصدار محجوز للتجربة (شكل 0x?a?a?a?a) — أي خادم QUIC مابيعرفوش فبيرد بالإصدارات اللي بيدعمها
const PROBE_VERSION: u32 = 0x1a2a_3a4a;

pub fn probe_packet(rng: &mut Rng) -> Vec<u8> {
    let mut p = Vec::with_capacity(1200);
    p.push(0xC0 | (rng.next() & 0x0F) as u8);
    p.extend_from_slice(&PROBE_VERSION.to_be_bytes());
    p.push(8);
    for _ in 0..8 { p.push((rng.next() & 0xFF) as u8); }
    p.push(8);
    for _ in 0..8 { p.push((rng.next() & 0xFF) as u8); }
    while p.len() < 1200 { p.push((rng.next() & 0xFF) as u8); }
    p
}

/// Version Negotiation: رأس طويل وإصدار = 0
pub fn is_vn(b: &[u8]) -> bool {
    b.len() >= 7 && b[0] & 0x80 != 0 && b[1..5] == [0, 0, 0, 0]
}

pub fn probe(addr: SocketAddr, timeout: Duration, tries: u32, rng: &mut Rng) -> (&'static str, Option<u32>) {
    let bind = if addr.is_ipv4() { "0.0.0.0:0" } else { "[::]:0" };
    let sock = match UdpSocket::bind(bind) { Ok(s) => s, Err(_) => return ("timeout", None) };
    // متوصّل: رسالة ICMP «المنفذ مقفول» بترجع كخطأ refused
    if sock.connect(addr).is_err() { return ("timeout", None); }
    let mut buf = [0u8; 1500];
    for _ in 0..tries.max(1) {
        let t = Instant::now();
        if let Err(e) = sock.send(&probe_packet(rng)) {
            if e.kind() == ErrorKind::ConnectionRefused { return ("refused", None); }
            continue;
        }
        let end = t + timeout;
        loop {
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() { break; }
            if sock.set_read_timeout(Some(left)).is_err() { break; }
            match sock.recv(&mut buf) {
                Ok(n) => {
                    let ms = Some(t.elapsed().as_millis() as u32);
                    return (if is_vn(&buf[..n]) { "vn" } else { "data" }, ms);
                }
                Err(e) if e.kind() == ErrorKind::ConnectionRefused => return ("refused", None),
                Err(e) if e.kind() == ErrorKind::Interrupted => continue,
                Err(_) => break,
            }
        }
    }
    ("timeout", None)
}

pub fn run(args: &[String]) -> i32 {
    let o = Opts::parse(args);
    let timeout = Duration::from_millis(o.u64("timeout-ms", 2500).clamp(200, 15_000));
    let tries = o.u64("tries", 2).clamp(1, 5) as u32;
    let threads = o.u64("threads", 16).clamp(1, 64) as usize;
    let targets: Vec<String> = o.rest.iter().map(|t| t.trim().to_string()).filter(|t| t.contains(':')).collect();
    if targets.is_empty() { return 0; }
    let queue = Arc::new(Mutex::new(targets.into_iter().collect::<VecDeque<String>>()));
    let mut hs = Vec::new();
    for _ in 0..threads {
        let q = Arc::clone(&queue);
        hs.push(std::thread::Builder::new().stack_size(256 * 1024).spawn(move || {
            let mut rng = Rng::new();
            loop {
                let t = match q.lock().ok().and_then(|mut g| g.pop_front()) { Some(t) => t, None => break };
                let addr = t.to_socket_addrs().ok().and_then(|mut a| a.find(|x| x.is_ipv4()));
                let (r, ms) = match addr { Some(a) => probe(a, timeout, tries, &mut rng), None => ("dns", None) };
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

    #[test]
    fn packet_shape() {
        let mut r = Rng::with_seed(7);
        let p = probe_packet(&mut r);
        assert_eq!(p.len(), 1200);
        assert_eq!(p[0] & 0xC0, 0xC0);
        assert_eq!(&p[1..5], &PROBE_VERSION.to_be_bytes());
        assert_eq!(p[5], 8);
        assert_eq!(p[14], 8);
        assert!(is_vn(&[0x80, 0, 0, 0, 0, 8, 1, 2, 3, 4, 5, 6, 7, 8]));
        assert!(!is_vn(&p));
    }

    #[test]
    fn gets_version_negotiation() {
        let srv = UdpSocket::bind("127.0.0.1:0").unwrap();
        let a = srv.local_addr().unwrap();
        std::thread::spawn(move || {
            let mut b = [0u8; 1500];
            if let Ok((n, from)) = srv.recv_from(&mut b) {
                assert_eq!(n, 1200);
                let vn = [0x80u8, 0, 0, 0, 0, 8, 1, 2, 3, 4, 5, 6, 7, 8, 8, 1, 2, 3, 4, 5, 6, 7, 8, 0, 0, 0, 1];
                let _ = srv.send_to(&vn, from);
            }
        });
        let mut r = Rng::with_seed(9);
        assert_eq!(probe(a, Duration::from_millis(500), 1, &mut r).0, "vn");
    }

    #[test]
    fn silent_port_times_out_or_refuses() {
        let srv = UdpSocket::bind("127.0.0.1:0").unwrap();
        let a = srv.local_addr().unwrap();
        let mut r = Rng::with_seed(11);
        assert_eq!(probe(a, Duration::from_millis(200), 1, &mut r).0, "timeout");
        drop(srv);
        let res = probe(a, Duration::from_millis(200), 1, &mut r).0;
        assert!(res == "refused" || res == "timeout", "{res}");
    }
}
