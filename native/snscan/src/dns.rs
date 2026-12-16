//! `snscan dns`: سؤال DNS (A) مباشرة لسيرفر DNS معيّن على UDP 53 — بدل dnsx.
//!
//!   snscan dns --resolver 1.1.1.1 [--port 53] [--timeout-ms 2000] [--retry 2] [--threads 8] host...
//!
//! سطر JSON لكل اسم:
//!   {"host":"x.com","a":["1.2.3.4"],"rcode":0}   ← السيرفر ردّ (a ممكن تبقى فاضية)
//!   {"host":"x.com","err":"timeout"}              ← ماوصلش رد

use crate::util::{esc, Opts, Rng};
use std::collections::VecDeque;
use std::io::Write;
use std::net::{SocketAddr, UdpSocket};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

/// سؤال A لاسم واحد (RD=1). None لو الاسم مش صالح.
pub fn build_query(id: u16, name: &str) -> Option<Vec<u8>> {
    let name = name.trim().trim_end_matches('.');
    if name.is_empty() || name.len() > 253 { return None; }
    let mut q = Vec::with_capacity(18 + name.len());
    q.extend_from_slice(&id.to_be_bytes());
    q.extend_from_slice(&[0x01, 0x00]); // RD
    q.extend_from_slice(&[0, 1, 0, 0, 0, 0, 0, 0]); // QD=1 AN=0 NS=0 AR=0
    for label in name.split('.') {
        let b = label.as_bytes();
        if b.is_empty() || b.len() > 63 || !b.iter().all(|c| c.is_ascii_alphanumeric() || *c == b'-' || *c == b'_') {
            return None;
        }
        q.push(b.len() as u8);
        q.extend_from_slice(b);
    }
    q.push(0);
    q.extend_from_slice(&[0, 1, 0, 1]); // A, IN
    Some(q)
}

/// بيتخطّى اسم (مع الضغط) ويرجّع المكان اللي بعده
fn skip_name(buf: &[u8], mut i: usize) -> Option<usize> {
    let mut guard = 0;
    loop {
        guard += 1;
        if guard > 128 { return None; }
        let len = *buf.get(i)? as usize;
        if len == 0 { return Some(i + 1); }
        if len & 0xC0 == 0xC0 {
            buf.get(i + 1)?;
            return Some(i + 2);
        }
        if len & 0xC0 != 0 { return None; }
        i += 1 + len;
    }
}

/// (rcode، عناوين A). Err لو الرد مش لسؤالنا أو مكسور.
pub fn parse_response(buf: &[u8], id: u16) -> Result<(u8, Vec<[u8; 4]>), &'static str> {
    if buf.len() < 12 { return Err("short"); }
    if u16::from_be_bytes([buf[0], buf[1]]) != id { return Err("id"); }
    if buf[2] & 0x80 == 0 { return Err("not-response"); }
    let rcode = buf[3] & 0x0F;
    let qd = u16::from_be_bytes([buf[4], buf[5]]) as usize;
    let an = u16::from_be_bytes([buf[6], buf[7]]) as usize;
    let mut i = 12;
    for _ in 0..qd {
        i = skip_name(buf, i).ok_or("qname")?;
        i += 4;
        if i > buf.len() { return Err("question"); }
    }
    let mut ips = Vec::new();
    for _ in 0..an {
        i = skip_name(buf, i).ok_or("aname")?;
        if i + 10 > buf.len() { return Err("answer"); }
        let typ = u16::from_be_bytes([buf[i], buf[i + 1]]);
        let class = u16::from_be_bytes([buf[i + 2], buf[i + 3]]);
        let rdlen = u16::from_be_bytes([buf[i + 8], buf[i + 9]]) as usize;
        i += 10;
        if i + rdlen > buf.len() { return Err("rdata"); }
        if typ == 1 && class == 1 && rdlen == 4 {
            ips.push([buf[i], buf[i + 1], buf[i + 2], buf[i + 3]]);
        }
        i += rdlen;
    }
    Ok((rcode, ips))
}

/// سؤال واحد بمحاولات. Ok((rcode, ips)) أو Err("timeout"/السبب)
pub fn query(server: SocketAddr, name: &str, timeout: Duration, retry: u64, rng: &mut Rng) -> Result<(u8, Vec<[u8; 4]>), String> {
    let sock = UdpSocket::bind("0.0.0.0:0").map_err(|e| format!("bind: {e}"))?;
    let mut last = String::from("timeout");
    for _ in 0..=retry {
        let id = (rng.next() & 0xFFFF) as u16;
        let q = build_query(id, name).ok_or_else(|| "bad-name".to_string())?;
        if let Err(e) = sock.send_to(&q, server) {
            last = format!("send: {e}");
            continue;
        }
        let end = Instant::now() + timeout;
        let mut buf = [0u8; 1500];
        loop {
            let left = end.saturating_duration_since(Instant::now());
            if left.is_zero() { break; }
            if sock.set_read_timeout(Some(left)).is_err() { break; }
            match sock.recv_from(&mut buf) {
                Ok((n, from)) => {
                    if from.ip() != server.ip() { continue; }
                    match parse_response(&buf[..n], id) {
                        Ok(r) => return Ok(r),
                        Err("id") => continue,
                        Err(e) => { last = e.to_string(); break; }
                    }
                }
                Err(_) => break,
            }
        }
    }
    Err(last)
}

pub fn run(args: &[String]) -> i32 {
    let o = Opts::parse(args);
    let resolver = o.str("resolver", "1.1.1.1");
    let port = o.u64("port", 53) as u16;
    let server: SocketAddr = match format!("{resolver}:{port}").parse() {
        Ok(s) => s,
        Err(_) => { eprintln!("bad resolver: {resolver}"); return 2; }
    };
    let timeout = Duration::from_millis(o.u64("timeout-ms", 2000).clamp(200, 15_000));
    let retry = o.u64("retry", 2).min(5);
    let threads = o.u64("threads", 8).clamp(1, 32) as usize;
    let hosts: Vec<String> = o.rest.iter().map(|h| h.trim().to_lowercase()).filter(|h| !h.is_empty()).collect();
    if hosts.is_empty() { return 0; }

    let queue = Arc::new(Mutex::new(hosts.into_iter().collect::<VecDeque<String>>()));
    let mut hs = Vec::new();
    for _ in 0..threads {
        let q = Arc::clone(&queue);
        hs.push(std::thread::Builder::new().stack_size(256 * 1024).spawn(move || {
            let mut rng = Rng::new();
            loop {
                let h = match q.lock().ok().and_then(|mut g| g.pop_front()) { Some(h) => h, None => break };
                let line = match query(server, &h, timeout, retry, &mut rng) {
                    Ok((rcode, ips)) => {
                        let a: Vec<String> = ips.iter().map(|b| format!("\"{}.{}.{}.{}\"", b[0], b[1], b[2], b[3])).collect();
                        format!("{{\"host\":\"{}\",\"a\":[{}],\"rcode\":{}}}", esc(&h), a.join(","), rcode)
                    }
                    Err(e) => format!("{{\"host\":\"{}\",\"err\":\"{}\"}}", esc(&h), esc(&e)),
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
    fn query_bytes() {
        let q = build_query(0x1234, "www.google.com").unwrap();
        assert_eq!(&q[..4], &[0x12, 0x34, 0x01, 0x00]);
        assert_eq!(&q[12..16], &[3, b'w', b'w', b'w']);
        assert_eq!(&q[q.len() - 5..], &[0, 0, 1, 0, 1]);
        assert!(build_query(1, "bad name.com").is_none());
        assert!(build_query(1, "").is_none());
    }

    fn fake_answer(q: &[u8], ips: &[[u8; 4]], rcode: u8) -> Vec<u8> {
        let mut r = q.to_vec();
        r[2] = 0x81; r[3] = 0x80 | rcode;
        r[6] = 0; r[7] = ips.len() as u8;
        for ip in ips {
            r.extend_from_slice(&[0xC0, 0x0C, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4]);
            r.extend_from_slice(ip);
        }
        r
    }

    #[test]
    fn parse_with_compression() {
        let q = build_query(7, "example.com").unwrap();
        let r = fake_answer(&q, &[[1, 2, 3, 4], [5, 6, 7, 8]], 0);
        let (rc, ips) = parse_response(&r, 7).unwrap();
        assert_eq!(rc, 0);
        assert_eq!(ips, vec![[1, 2, 3, 4], [5, 6, 7, 8]]);
        assert_eq!(parse_response(&r, 8), Err("id"));
        let nx = fake_answer(&q, &[], 3);
        assert_eq!(parse_response(&nx, 7).unwrap().0, 3);
        assert!(parse_response(&r[..r.len() - 2], 7).is_err());
    }

    #[test]
    fn query_against_local_server() {
        let srv = UdpSocket::bind("127.0.0.1:0").unwrap();
        let addr = srv.local_addr().unwrap();
        std::thread::spawn(move || {
            let mut b = [0u8; 512];
            // أول سؤال: مانردّش (عشان المحاولة التانية تتجرّب)، التاني: نرد
            let _ = srv.recv_from(&mut b).unwrap();
            let (n, from) = srv.recv_from(&mut b).unwrap();
            let r = fake_answer(&b[..n], &[[9, 9, 9, 9]], 0);
            srv.send_to(&r, from).unwrap();
        });
        let mut rng = Rng::with_seed(5);
        let r = query(addr, "x.com", Duration::from_millis(300), 1, &mut rng).unwrap();
        assert_eq!(r.1, vec![[9, 9, 9, 9]]);
    }

    #[test]
    fn query_timeout() {
        let srv = UdpSocket::bind("127.0.0.1:0").unwrap();
        let addr = srv.local_addr().unwrap();
        let mut rng = Rng::with_seed(9);
        let r = query(addr, "x.com", Duration::from_millis(150), 0, &mut rng);
        assert_eq!(r, Err("timeout".to_string()));
        drop(srv);
    }
}
