//! masque — عميل MASQUE بسيط لـSniTunnel.
//!
//! بيقرأ الإعداد من stdin (سطور `key=value`):
//!   proxy=https://snitunnel.site:443
//!   sni=snitunnel.site
//!   alpn=h3
//!   masque_path=/.well-known/masque/udp/
//!   host=real-inner-target.example           (hostname on the other side of the tunnel)
//!   socks_port=0                              (0 = اختر port تلقائي)
//!
//! بيطبع على stdout:
//!   {"status":"listening","socks_port":12345}
//!   {"status":"connected","rtt_ms":87}
//!   {"status":"error","reason":"..."}
//!
//! الـfile ده هو scaffold يبني بس. protocol handling الكامل للـMASQUE
//! CONNECT-UDP (RFC 9298) هيتضاف في commit لاحق من Phase 4.

use anyhow::{anyhow, Context, Result};
use quinn::{ClientConfig, Endpoint};
use std::collections::HashMap;
use std::io::{BufRead, Write};
use std::net::SocketAddr;
use std::sync::Arc;
use std::time::Duration;
use tokio::net::TcpListener;

#[derive(Debug, Clone)]
struct Config {
    proxy_url: String,
    sni: String,
    alpn: Vec<u8>,
    masque_path: String,
    host: String,
    socks_port: u16,
}

impl Config {
    fn from_stdin() -> Result<Self> {
        let mut kv: HashMap<String, String> = HashMap::new();
        for line in std::io::stdin().lock().lines() {
            let l = line?;
            let t = l.trim();
            if t.is_empty() || t.starts_with('#') { continue; }
            if let Some((k, v)) = t.split_once('=') {
                kv.insert(k.trim().to_string(), v.trim().to_string());
            }
        }
        Ok(Config {
            proxy_url:   kv.remove("proxy").ok_or_else(|| anyhow!("missing proxy"))?,
            sni:         kv.remove("sni").ok_or_else(|| anyhow!("missing sni"))?,
            alpn:        kv.remove("alpn").unwrap_or_else(|| "h3".into()).into_bytes(),
            masque_path: kv.remove("masque_path").unwrap_or_else(|| "/.well-known/masque/udp/".into()),
            host:        kv.remove("host").ok_or_else(|| anyhow!("missing host"))?,
            socks_port:  kv.remove("socks_port").and_then(|s| s.parse().ok()).unwrap_or(0),
        })
    }
}

#[derive(serde::Serialize)]
#[allow(dead_code)]
struct Status<'a> {
    status: &'a str,
    #[serde(skip_serializing_if = "Option::is_none")] socks_port: Option<u16>,
    #[serde(skip_serializing_if = "Option::is_none")] rtt_ms: Option<u64>,
    #[serde(skip_serializing_if = "Option::is_none")] reason: Option<&'a str>,
}

fn emit(line: &str) {
    println!("{}", line);
    let _ = std::io::stdout().flush();
}

fn make_client_config(sni: &str, alpn: &[u8]) -> Result<ClientConfig> {
    // ring default provider
    rustls::crypto::ring::default_provider()
        .install_default()
        .map_err(|_| anyhow!("failed to install ring provider"))?;

    let roots = rustls::RootCertStore::from_iter(webpki_roots::TLS_SERVER_ROOTS.iter().cloned());
    let mut tls = rustls::ClientConfig::builder()
        .with_root_certificates(roots)
        .with_no_client_auth();
    tls.alpn_protocols = vec![alpn.to_vec()];
    tls.enable_sni = true;

    // اسم الـSNI بيدخل في رسالة الـClientHello؛ quinn بيقرأه من server_name في connect()
    let _ = sni;

    let quic_cfg = quinn::crypto::rustls::QuicClientConfig::try_from(tls)
        .map_err(|e| anyhow!("quic client cfg: {e:?}"))?;
    Ok(ClientConfig::new(Arc::new(quic_cfg)))
}

async fn resolve_proxy(url: &str) -> Result<(String, SocketAddr)> {
    // url: https://host:port — لازم نفصل host و port، ونحلّل host عبر TcpStream resolver
    let u = url::Url::parse(url).map_err(|_| anyhow!("bad proxy url"))?;
    let host = u.host_str().ok_or_else(|| anyhow!("no host"))?.to_string();
    let port = u.port().unwrap_or(443);
    let addr = tokio::net::lookup_host((host.as_str(), port)).await?
        .next().ok_or_else(|| anyhow!("dns empty"))?;
    Ok((host, addr))
}

async fn open_masque(cfg: &Config) -> Result<quinn::Connection> {
    let client_cfg = make_client_config(&cfg.sni, &cfg.alpn)?;
    let mut endpoint = Endpoint::client("0.0.0.0:0".parse()?)?;
    endpoint.set_default_client_config(client_cfg);

    let (_host, addr) = resolve_proxy(&cfg.proxy_url).await?;
    let conn = endpoint.connect(addr, &cfg.sni)
        .map_err(|e| anyhow!("connect: {e:?}"))?
        .await
        .map_err(|e| anyhow!("handshake: {e:?}"))?;
    Ok(conn)
}

async fn run_socks(conn: Arc<quinn::Connection>, listener: TcpListener) -> Result<()> {
    // SOCKS5 server على localhost. بيقبل CONNECT بس (UDP ASSOCIATE بعدين
    // لما MASQUE CONNECT-UDP يبقى موصّل). TCP CONNECT بيُرفض لأن MASQUE هنا
    // للـUDP forwarding. الـclient لازم يستخدم SOCKS5 UDP ASSOCIATE.
    loop {
        let (stream, peer) = match listener.accept().await {
            Ok(x) => x,
            Err(e) => { log::warn!("accept: {e:?}"); continue; }
        };
        let conn_ref = Arc::clone(&conn);
        tokio::spawn(async move {
            if let Err(e) = handle_socks5(stream, conn_ref).await {
                log::debug!("socks5 from {peer}: {e:?}");
            }
        });
    }
}

async fn handle_socks5(mut stream: tokio::net::TcpStream, _conn: Arc<quinn::Connection>) -> Result<()> {
    use tokio::io::{AsyncReadExt, AsyncWriteExt};

    // ---- auth negotiation (RFC 1928 §3) ----
    let mut hdr = [0u8; 2];
    stream.read_exact(&mut hdr).await?;
    if hdr[0] != 0x05 {
        return Err(anyhow!("not SOCKS5 (got ver={:#x})", hdr[0]));
    }
    let nmethods = hdr[1] as usize;
    let mut methods = vec![0u8; nmethods];
    stream.read_exact(&mut methods).await?;
    if !methods.contains(&0x00) {
        // ما ندعمش غير "no authentication"
        stream.write_all(&[0x05, 0xff]).await?;
        return Err(anyhow!("client doesn't support no-auth"));
    }
    stream.write_all(&[0x05, 0x00]).await?;

    // ---- request (RFC 1928 §4) ----
    let mut req = [0u8; 4];
    stream.read_exact(&mut req).await?;
    let ver = req[0];
    let cmd = req[1];
    // req[2] RSV
    let atyp = req[3];
    if ver != 0x05 {
        reply_fail(&mut stream, 0x01).await?; // general failure
        return Err(anyhow!("bad ver"));
    }
    // ATYP parse (we need to read dst to keep the stream in sync even on error)
    let (_dst_host, _dst_port) = match atyp {
        0x01 => {
            // IPv4
            let mut buf = [0u8; 6];
            stream.read_exact(&mut buf).await?;
            let h = format!("{}.{}.{}.{}", buf[0], buf[1], buf[2], buf[3]);
            let p = u16::from_be_bytes([buf[4], buf[5]]);
            (h, p)
        }
        0x03 => {
            // DOMAIN
            let mut lb = [0u8; 1];
            stream.read_exact(&mut lb).await?;
            let mut name = vec![0u8; lb[0] as usize];
            stream.read_exact(&mut name).await?;
            let mut pb = [0u8; 2];
            stream.read_exact(&mut pb).await?;
            (String::from_utf8_lossy(&name).into_owned(), u16::from_be_bytes(pb))
        }
        0x04 => {
            // IPv6
            let mut buf = [0u8; 18];
            stream.read_exact(&mut buf).await?;
            let p = u16::from_be_bytes([buf[16], buf[17]]);
            (format!("[ipv6:{}]", hex_short(&buf[..16])), p)
        }
        _ => {
            reply_fail(&mut stream, 0x08).await?; // address type not supported
            return Err(anyhow!("bad atyp"));
        }
    };

    match cmd {
        0x01 => {
            // CONNECT (TCP) — غير مدعوم عبر MASQUE CONNECT-UDP. نرفض بـ"command not supported".
            reply_fail(&mut stream, 0x07).await?;
            Ok(())
        }
        0x03 => {
            // UDP ASSOCIATE — هنا هيحصل الـMASQUE CONNECT-UDP + capsule forwarding
            // (ينفذ في commit لاحق). لحد ما يبقى جاهز، نرد "general failure".
            reply_fail(&mut stream, 0x01).await?;
            Ok(())
        }
        0x02 => {
            // BIND — غير مدعوم
            reply_fail(&mut stream, 0x07).await?;
            Ok(())
        }
        _ => {
            reply_fail(&mut stream, 0x07).await?;
            Ok(())
        }
    }
}

async fn reply_fail(stream: &mut tokio::net::TcpStream, code: u8) -> Result<()> {
    use tokio::io::AsyncWriteExt;
    // VER REP RSV ATYP(IPv4) BND.ADDR(4) BND.PORT(2)
    let buf = [0x05, code, 0x00, 0x01, 0, 0, 0, 0, 0, 0];
    stream.write_all(&buf).await?;
    Ok(())
}

fn hex_short(bytes: &[u8]) -> String {
    bytes.iter().map(|b| format!("{:02x}", b)).collect::<String>()
}

#[tokio::main]
async fn main() -> Result<()> {
    env_logger::Builder::from_default_env()
        .format_timestamp_millis()
        .init();

    let cfg = Config::from_stdin()
        .with_context(|| "failed to parse config from stdin")?;

    // Bind SOCKS first so caller can learn the port even if MASQUE connect fails.
    let listener = TcpListener::bind(("127.0.0.1", cfg.socks_port)).await?;
    let local = listener.local_addr()?;
    emit(&serde_json::to_string(&Status {
        status: "listening",
        socks_port: Some(local.port()),
        rtt_ms: None,
        reason: None,
    }).unwrap());

    // Try MASQUE handshake
    match tokio::time::timeout(Duration::from_secs(10), open_masque(&cfg)).await {
        Ok(Ok(conn)) => {
            emit(&serde_json::to_string(&Status {
                status: "connected",
                socks_port: None,
                rtt_ms: Some(conn.rtt().as_millis() as u64),
                reason: None,
            }).unwrap());
            if let Err(e) = run_socks(Arc::new(conn), listener).await {
                emit(&serde_json::to_string(&Status {
                    status: "error",
                    socks_port: None, rtt_ms: None,
                    reason: Some(&format!("{e:?}")),
                }).unwrap());
            }
        }
        Ok(Err(e)) => emit(&serde_json::to_string(&Status {
            status: "error", socks_port: None, rtt_ms: None,
            reason: Some(&format!("handshake: {e:?}")),
        }).unwrap()),
        Err(_) => emit(&serde_json::to_string(&Status {
            status: "error", socks_port: None, rtt_ms: None,
            reason: Some("handshake timeout"),
        }).unwrap()),
    }
    Ok(())
}
