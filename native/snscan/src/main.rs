//! snscan — محرك الفحص بتاع SniTunnel (2.78). Rust من غير أي مكتبة خارجية، برنامج واحد صغير بدل dnsx وCloudflareSpeedTest.
//! التطبيق بيشغّله من jniLibs (libsnscan.so) وبيقرا سطور JSON من الخرج.
//!
//!   snscan version
//!   snscan dns --resolver 1.1.1.1 host...        (راجع dns.rs)
//!   snscan cf --port 443 --cidr 104.16.0.0/13 ... (راجع cf.rs)

mod cf;
mod dns;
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
        _ => {
            eprintln!("usage: snscan version | dns --resolver IP host... | cf --port N --cidr A.B.C.D/N ...");
            2
        }
    };
    std::process::exit(code);
}
