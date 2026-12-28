//! masque-server — سيرفر QUIC/MASQUE لـSniTunnel (بيشتغل على Contabo).
//!
//! المرحلة 1 (handshake + probe):
//!   سيرفر QUIC بـALPN=h3 بيكمّل الـTLS 1.3 handshake، وبيرد على bidi stream
//!   بـ"PONG". ده بالظبط اللي DPI بتاع فودافون بيشوفه: QUIC أصلي على 443.
//!   الهدف: نثبت إن QUIC الحقيقي بـSNI مزيّف بيعدّي.
//!
//! المرحلة 2 (لاحقاً): HTTP/3 CONNECT-UDP relay (RFC 9298).
//!
//! الشهادة:
//!   --self-signed [CN]      يولّد شهادة ذاتية (للـinsecure/تمويه) — يقبل أي SNI
//!   --cert PATH --key PATH   شهادة Let's Encrypt حقيقية
//!
//! التشغيل:
//!   masque-server --port 443 --self-signed snitunnel.site
//!   masque-server --port 443 --cert /etc/letsencrypt/live/snitunnel.site/fullchain.pem \
//!                            --key  /etc/letsencrypt/live/snitunnel.site/privkey.pem

use anyhow::{anyhow, Context, Result};
use quinn::{Endpoint, ServerConfig};
use std::net::SocketAddr;
use std::sync::Arc;

use rustls::pki_types::{CertificateDer, PrivateKeyDer};

struct Args {
    port: u16,
    cert: Option<String>,
    key: Option<String>,
    self_signed_cn: Option<String>,
}

fn parse_args() -> Result<Args> {
    let mut a = Args { port: 443, cert: None, key: None, self_signed_cn: None };
    let mut it = std::env::args().skip(1);
    while let Some(arg) = it.next() {
        match arg.as_str() {
            "--port" => a.port = it.next().context("--port value")?.parse().context("--port")?,
            "--cert" => a.cert = Some(it.next().context("--cert value")?),
            "--key"  => a.key = Some(it.next().context("--key value")?),
            "--self-signed" => {
                // الوسيط اختياري: لو اللي بعده flag أو مفيش، استخدم اسم افتراضي
                a.self_signed_cn = Some("snitunnel.site".into());
                // ماننفعش نستهلك flag بالغلط — نسيب CN الافتراضي
            }
            other if other.starts_with("--self-signed=") => {
                a.self_signed_cn = Some(other["--self-signed=".len()..].to_string());
            }
            "-h" | "--help" => {
                eprintln!("usage: masque-server --port 443 [--self-signed[=CN] | --cert P --key P]");
                std::process::exit(0);
            }
            _ => return Err(anyhow!("unknown arg: {arg}")),
        }
    }
    Ok(a)
}

/// شهادة + مفتاح: إما من Let's Encrypt PEM أو ذاتية التوقيع.
fn load_cert(args: &Args) -> Result<(Vec<CertificateDer<'static>>, PrivateKeyDer<'static>)> {
    if let (Some(cp), Some(kp)) = (&args.cert, &args.key) {
        let cert_pem = std::fs::read(cp).with_context(|| format!("read cert {cp}"))?;
        let key_pem  = std::fs::read(kp).with_context(|| format!("read key {kp}"))?;
        let certs: Vec<CertificateDer<'static>> =
            rustls_pemfile::certs(&mut &cert_pem[..]).collect::<Result<_, _>>()?;
        if certs.is_empty() { return Err(anyhow!("no certs in {cp}")); }
        let key = rustls_pemfile::private_key(&mut &key_pem[..])?
            .ok_or_else(|| anyhow!("no private key in {kp}"))?;
        eprintln!("{}", json_line("cert", "letsencrypt", Some(cp)));
        Ok((certs, key))
    } else {
        let cn = args.self_signed_cn.clone().unwrap_or_else(|| "snitunnel.site".into());
        let certified = rcgen::generate_simple_self_signed(vec![cn.clone()])
            .context("generate self-signed")?;
        let cert_der = CertificateDer::from(certified.cert.der().to_vec());
        let key_der  = PrivateKeyDer::try_from(certified.key_pair.serialize_der())
            .map_err(|e| anyhow!("key der: {e}"))?;
        eprintln!("{}", json_line("cert", "self-signed", Some(&cn)));
        Ok((vec![cert_der], key_der))
    }
}

fn json_line(k: &str, v: &str, extra: Option<&str>) -> String {
    match extra {
        Some(e) => format!(r#"{{"{k}":"{v}","detail":"{}"}}"#, e.replace('"', "'")),
        None => format!(r#"{{"{k}":"{v}"}}"#),
    }
}

fn make_server_config(args: &Args) -> Result<ServerConfig> {
    rustls::crypto::ring::default_provider()
        .install_default()
        .map_err(|_| anyhow!("install ring provider"))?;

    let (certs, key) = load_cert(args)?;

    let mut tls = rustls::ServerConfig::builder()
        .with_no_client_auth()
        .with_single_cert(certs, key)
        .context("rustls server config")?;
    // ALPN: h3 (+ hq-interop للتوافق أثناء الاختبار)
    tls.alpn_protocols = vec![b"h3".to_vec()];
    tls.max_early_data_size = u32::MAX;

    let quic = quinn::crypto::rustls::QuicServerConfig::try_from(tls)
        .map_err(|e| anyhow!("quic server cfg: {e:?}"))?;
    let mut server_config = ServerConfig::with_crypto(Arc::new(quic));

    // transport: idle timeout معقول + datagrams متفعّلة (للـMASQUE لاحقاً)
    let mut transport = quinn::TransportConfig::default();
    transport.max_idle_timeout(Some(std::time::Duration::from_secs(30).try_into()?));
    transport.datagram_receive_buffer_size(Some(1024 * 1024));
    server_config.transport = Arc::new(transport);

    Ok(server_config)
}

async fn handle_conn(conn: quinn::Incoming) {
    let remote = conn.remote_address();
    let connection = match conn.await {
        Ok(c) => c,
        Err(e) => { log::debug!("handshake {remote}: {e}"); return; }
    };
    log::info!("connected: {remote} (sni-camouflaged QUIC ok)");

    // probe: أي bidi stream بيرجع PONG. datagrams بترجع echo.
    loop {
        tokio::select! {
            bi = connection.accept_bi() => {
                match bi {
                    Ok((mut send, mut recv)) => {
                        let _ = recv.read_to_end(64 * 1024).await;
                        let msg = format!("PONG {remote}\n");
                        let _ = send.write_all(msg.as_bytes()).await;
                        let _ = send.finish();
                    }
                    Err(_) => break,
                }
            }
            dg = connection.read_datagram() => {
                match dg {
                    Ok(bytes) => { let _ = connection.send_datagram(bytes); }
                    Err(_) => break,
                }
            }
        }
    }
    log::debug!("closed: {remote}");
}

#[tokio::main]
async fn main() -> Result<()> {
    env_logger::Builder::from_env(env_logger::Env::default().default_filter_or("info"))
        .format_timestamp_millis()
        .init();

    let args = parse_args()?;
    let server_config = make_server_config(&args)?;
    let addr: SocketAddr = format!("0.0.0.0:{}", args.port).parse()?;
    let endpoint = Endpoint::server(server_config, addr)
        .with_context(|| format!("bind UDP {}", args.port))?;

    eprintln!("{}", json_line("status", "listening", Some(&format!("0.0.0.0:{}", args.port))));
    log::info!("masque-server listening on UDP {} (ALPN h3)", args.port);

    while let Some(incoming) = endpoint.accept().await {
        tokio::spawn(handle_conn(incoming));
    }
    Ok(())
}
