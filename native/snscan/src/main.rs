//! snscan — محرك الفحص بتاع SniTunnel (2.78). Rust، برنامج واحد صغير بدل dnsx وCloudflareSpeedTest. كله std بس، ما عدا
//! cfdeep (2.99.52): محتاج TLS حقيقي، فبيستخدم مكتبات تشفير Rust صافية (من غير مترجم C).
//! التطبيق بيشغّله من jniLibs (libsnscan.so) وبيقرا سطور JSON من الخرج.
//!
//!   snscan version
//!   snscan dns --resolver 1.1.1.1 host...        (راجع dns.rs)
//!   snscan cf --port 443 --cidr 104.16.0.0/13 ... (راجع cf.rs)
//!   snscan cfdeep --host H --path P ...         (2.99.52 — راجع deep.rs)
//!   snscan tls --sni NAME host:port...           (2.84 — راجع tls.rs)
//!   snscan quic host:port...                      (2.84 — راجع quic.rs)

mod cert;
mod cf;
mod deep;
mod dns;
mod quic;
mod tls;
mod tls13;
mod util;

fn main() {
    let args: Vec<String> = std::env::args().skip(1).collect();
    let code = match args.first().map(|s| s.as_str()) {
        Some("version") => {
            println!("{{\"version\":\"{}\"}}", env!("CARGO_PKG_VERSION"));
            0
        }
        Some("dns") => dns::run(&args[1..]),
        Some("cf") => cf::run(&args[1..]),
        Some("cfdeep") => deep::run(&args[1..]),
        Some("tls") => tls::run(&args[1..]),
        Some("quic") => quic::run(&args[1..]),
        _ => {
            eprintln!("usage: snscan version | dns --resolver IP host... | cf --port N --cidr A.B.C.D/N ... | cfdeep --host H --path P ip:port... | tls --sni NAME host:port... | quic host:port...");
            2
        }
    };
    std::process::exit(code);
}
