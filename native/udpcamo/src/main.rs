//! udpcamo — SNI Tunnel UDP camouflage probe.
//!
//! بيختبر لو الشبكة بتعدّي UDP mo3am XOR بمفتاح مشترك. لو عدّى، يبقى الطبقة
//! دي تنفع تحمل MASQUE/HTTP3 فوقها لاحقاً.
//!
//! Client mode:  udpcamo client --target IP:PORT --key HEX64 --count N
//!     يبعت N packets كل packet فيه nonce + "ping" مُشفَّر XOR
//!     يستنى 2s لكل رد
//!     يطبع JSON على stdout:
//!        {"sent":N,"ok":M,"rtt_ms":[..], "status":"done"}
//!
//! Server mode:  udpcamo server --port PORT --key HEX64
//!     يسمع UDP، يفك XOR، يتأكد إن plaintext بيبدأ بـ"camo:"
//!     يرد بـ XOR على "camo:ok" + nonce مرجوع للـclient
//!     يحبط أي packet مش موقّع بالشكل الصحيح (منع echo abuse)

use anyhow::{anyhow, Context, Result};
use rand::RngCore;
use std::time::{Duration, Instant};
use tokio::net::UdpSocket;
use tokio::time::timeout;

const PING: &[u8] = b"camo:ping";
const PONG: &[u8] = b"camo:pong";
const MAX_PKT: usize = 1400;

fn parse_key(hex: &str) -> Result<Vec<u8>> {
    if hex.len() % 2 != 0 || hex.len() < 16 {
        return Err(anyhow!("key must be hex, at least 8 bytes (16 chars)"));
    }
    let mut out = Vec::with_capacity(hex.len() / 2);
    for i in (0..hex.len()).step_by(2) {
        let b = u8::from_str_radix(&hex[i..i + 2], 16)
            .map_err(|_| anyhow!("bad hex at {}", i))?;
        out.push(b);
    }
    Ok(out)
}

/// XOR data بـkey مكرر. in-place.
fn xor(data: &mut [u8], key: &[u8]) {
    for (i, b) in data.iter_mut().enumerate() {
        *b ^= key[i % key.len()];
    }
}

async fn run_client(target: &str, key: Vec<u8>, count: usize) -> Result<()> {
    let sock = UdpSocket::bind("0.0.0.0:0").await
        .context("bind local udp socket")?;
    sock.connect(target).await.context("connect to target")?;

    let mut sent = 0usize;
    let mut ok = 0usize;
    let mut rtts: Vec<u128> = Vec::with_capacity(count);
    let mut failures: Vec<String> = Vec::new();

    for i in 0..count {
        let mut nonce = [0u8; 8];
        rand::thread_rng().fill_bytes(&mut nonce);

        // payload: nonce(8) + PING(9) = 17 bytes
        let mut pkt = Vec::with_capacity(nonce.len() + PING.len());
        pkt.extend_from_slice(&nonce);
        pkt.extend_from_slice(PING);
        xor(&mut pkt, &key);

        let t0 = Instant::now();
        if sock.send(&pkt).await.is_err() {
            failures.push(format!("send {} failed", i));
            sent += 1;
            continue;
        }
        sent += 1;

        let mut buf = [0u8; MAX_PKT];
        match timeout(Duration::from_secs(2), sock.recv(&mut buf)).await {
            Ok(Ok(n)) => {
                let mut recv = buf[..n].to_vec();
                xor(&mut recv, &key);
                // expected: nonce(8) + PONG(9)
                if recv.len() >= nonce.len() + PONG.len()
                    && &recv[..nonce.len()] == &nonce
                    && &recv[nonce.len()..nonce.len() + PONG.len()] == PONG
                {
                    ok += 1;
                    rtts.push(t0.elapsed().as_millis());
                } else {
                    failures.push(format!("pkt {} bad response (len={})", i, recv.len()));
                }
            }
            Ok(Err(e)) => failures.push(format!("pkt {} recv err: {e:?}", i)),
            Err(_)     => failures.push(format!("pkt {} timeout", i)),
        }

        // جيتر بسيط عشان ما يبقاش pattern واضح
        tokio::time::sleep(Duration::from_millis(100 + (i as u64 * 23) % 200)).await;
    }

    let median_rtt: Option<u128> = if !rtts.is_empty() {
        let mut r = rtts.clone();
        r.sort();
        Some(r[r.len() / 2])
    } else { None };

    let rtts_json = rtts.iter().map(|r| r.to_string()).collect::<Vec<_>>().join(",");
    let fail_json = failures.iter()
        .map(|f| format!("\"{}\"", f.replace('"', "\\\"")))
        .collect::<Vec<_>>().join(",");
    println!(
        "{{\"sent\":{},\"ok\":{},\"loss_pct\":{:.1},\"median_rtt_ms\":{},\"rtts\":[{}],\"failures\":[{}]}}",
        sent, ok,
        if sent > 0 { (sent - ok) as f64 * 100.0 / sent as f64 } else { 0.0 },
        median_rtt.map(|v| v.to_string()).unwrap_or_else(|| "null".into()),
        rtts_json, fail_json,
    );
    Ok(())
}

async fn run_server(port: u16, key: Vec<u8>) -> Result<()> {
    let bind = format!("0.0.0.0:{}", port);
    let sock = UdpSocket::bind(&bind).await.context("bind server socket")?;
    eprintln!("udpcamo server listening on {} (key hash: {:08x})", bind, hash_key(&key));

    let mut buf = [0u8; MAX_PKT];
    loop {
        let (n, peer) = match sock.recv_from(&mut buf).await {
            Ok(x) => x,
            Err(e) => { eprintln!("recv err: {e:?}"); continue; }
        };
        if n < 8 + PING.len() { continue; }
        let mut pkt = buf[..n].to_vec();
        xor(&mut pkt, &key);
        // تحقّق التوقيع
        let (nonce, rest) = pkt.split_at(8);
        if rest.len() < PING.len() || &rest[..PING.len()] != PING {
            // packet غلط — ما نردّش (يمنع abuse للـecho)
            continue;
        }
        // ردّ: nonce + PONG
        let mut resp = Vec::with_capacity(8 + PONG.len());
        resp.extend_from_slice(nonce);
        resp.extend_from_slice(PONG);
        xor(&mut resp, &key);
        let _ = sock.send_to(&resp, peer).await;
    }
}

/// hash بسيط للـkey (نطبعه عشان المستخدم يتأكد إن الاتنين نفس المفتاح).
fn hash_key(key: &[u8]) -> u32 {
    let mut h: u32 = 0x811c9dc5;
    for &b in key {
        h ^= b as u32;
        h = h.wrapping_mul(0x01000193);
    }
    h
}

#[tokio::main]
async fn main() -> Result<()> {
    let args: Vec<String> = std::env::args().collect();
    if args.len() < 2 {
        eprintln!("usage:\n  udpcamo client --target IP:PORT --key HEX --count N\n  udpcamo server --port PORT --key HEX");
        std::process::exit(2);
    }
    let get = |name: &str| -> Option<String> {
        let mut it = args.iter();
        while let Some(a) = it.next() {
            if a == name { return it.next().cloned(); }
        }
        None
    };
    match args[1].as_str() {
        "client" => {
            let target = get("--target").ok_or_else(|| anyhow!("missing --target"))?;
            let key = parse_key(&get("--key").ok_or_else(|| anyhow!("missing --key"))?)?;
            let count: usize = get("--count").unwrap_or_else(|| "5".into())
                .parse().context("--count")?;
            run_client(&target, key, count).await
        }
        "server" => {
            let port: u16 = get("--port").unwrap_or_else(|| "8443".into())
                .parse().context("--port")?;
            let key = parse_key(&get("--key").ok_or_else(|| anyhow!("missing --key"))?)?;
            run_server(port, key).await
        }
        _ => {
            eprintln!("unknown command: {}", args[1]);
            std::process::exit(2);
        }
    }
}
