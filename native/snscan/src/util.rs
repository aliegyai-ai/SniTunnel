//! مساعدات صغيرة: قراية الأوامر، JSON، رقم عشوائي، ونطاقات IPv4 — من غير أي مكتبة خارجية.

use std::collections::HashMap;
use std::io::Read;
use std::time::{SystemTime, UNIX_EPOCH};

/// الأوامر: `--key value` (ممكن تتكرر) والباقي أسماء/عناوين.
pub struct Opts {
    flags: HashMap<String, Vec<String>>,
    pub rest: Vec<String>,
}

impl Opts {
    pub fn parse(args: &[String]) -> Opts {
        let mut flags: HashMap<String, Vec<String>> = HashMap::new();
        let mut rest = Vec::new();
        let mut i = 0;
        while i < args.len() {
            let a = &args[i];
            if let Some(k) = a.strip_prefix("--") {
                let v = args.get(i + 1).cloned().unwrap_or_default();
                flags.entry(k.to_string()).or_default().push(v);
                i += 2;
            } else {
                rest.push(a.clone());
                i += 1;
            }
        }
        Opts { flags, rest }
    }

    pub fn str(&self, k: &str, def: &str) -> String {
        self.flags.get(k).and_then(|v| v.last()).cloned().unwrap_or_else(|| def.to_string())
    }

    pub fn all(&self, k: &str) -> Vec<String> {
        self.flags.get(k).cloned().unwrap_or_default()
    }

    pub fn u64(&self, k: &str, def: u64) -> u64 {
        self.flags.get(k).and_then(|v| v.last()).and_then(|s| s.parse().ok()).unwrap_or(def)
    }

    pub fn f64(&self, k: &str, def: f64) -> f64 {
        self.flags.get(k).and_then(|v| v.last()).and_then(|s| s.parse().ok()).unwrap_or(def)
    }
}

/// نص آمن جوه JSON
pub fn esc(s: &str) -> String {
    let mut o = String::with_capacity(s.len() + 2);
    for c in s.chars() {
        match c {
            '"' => o.push_str("\\\""),
            '\\' => o.push_str("\\\\"),
            '\n' => o.push_str("\\n"),
            '\r' => o.push_str("\\r"),
            '\t' => o.push_str("\\t"),
            c if (c as u32) < 0x20 => o.push_str(&format!("\\u{:04x}", c as u32)),
            c => o.push(c),
        }
    }
    o
}

/// xorshift64* — كفاية لاختيار عيّنة عناوين. المفاتيح ([Rng::bytes]) من /dev/urandom
pub struct Rng(u64);

impl Rng {
    pub fn new() -> Rng {
        let t = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_nanos() as u64).unwrap_or(0x9E37_79B9);
        let seed = t ^ ((std::process::id() as u64) << 32) ^ 0x2545_F491_4F6C_DD1D;
        Rng(if seed == 0 { 1 } else { seed })
    }

    #[cfg(test)]
    pub fn with_seed(s: u64) -> Rng {
        Rng(if s == 0 { 1 } else { s })
    }

    pub fn next(&mut self) -> u64 {
        let mut x = self.0;
        x ^= x >> 12;
        x ^= x << 25;
        x ^= x >> 27;
        self.0 = x;
        x.wrapping_mul(0x2545_F491_4F6C_DD1D)
    }

    /// بايتات عشوائية تنفع مفتاح (ولو /dev/urandom مش متاح — مابيحصلش على أندرويد — نرجع للعادي)
    pub fn bytes<const N: usize>(&mut self) -> [u8; N] {
        let mut b = [0u8; N];
        if std::fs::File::open("/dev/urandom").and_then(|mut f| f.read_exact(&mut b)).is_err() {
            for x in &mut b { *x = self.next() as u8; }
        }
        b
    }

    /// رقم من 0 لحد n-1
    pub fn below(&mut self, n: u64) -> u64 {
        if n == 0 { 0 } else { self.next() % n }
    }

    pub fn shuffle<T>(&mut self, v: &mut [T]) {
        let n = v.len();
        if n < 2 { return; }
        for i in (1..n).rev() {
            let j = self.below(i as u64 + 1) as usize;
            v.swap(i, j);
        }
    }
}

pub fn parse_v4(s: &str) -> Option<u32> {
    let p: Vec<&str> = s.trim().split('.').collect();
    if p.len() != 4 { return None; }
    let mut v: u32 = 0;
    for x in p {
        let n: u32 = x.parse().ok()?;
        if n > 255 { return None; }
        v = (v << 8) | n;
    }
    Some(v)
}

pub fn v4_str(v: u32) -> String {
    format!("{}.{}.{}.{}", v >> 24, (v >> 16) & 0xFF, (v >> 8) & 0xFF, v & 0xFF)
}

/// "104.16.0.0/13" → (أول عنوان، عدد البتات)
pub fn parse_cidr(s: &str) -> Option<(u32, u8)> {
    let (a, b) = s.trim().split_once('/')?;
    let bits: u8 = b.parse().ok()?;
    if bits > 32 { return None; }
    let ip = parse_v4(a)?;
    let mask: u32 = if bits == 0 { 0 } else { u32::MAX << (32 - bits) };
    Some((ip & mask, bits))
}

/// عيّنة: [per24] عنوان عشوائي من كل /24 في كل نطاق (من غير .0 و.255). النطاق الأصغر من /24 بيتعامل كبلوك واحد.
pub fn sample(cidrs: &[(u32, u8)], per24: u64, rng: &mut Rng) -> Vec<u32> {
    let mut out = Vec::new();
    for &(base, bits) in cidrs {
        if bits >= 24 {
            let size: u64 = 1u64 << (32 - bits as u32);
            if size == 1 { out.push(base); continue; }
            for _ in 0..per24.min(size) {
                let off = if size > 2 { 1 + rng.below(size - 2) } else { rng.below(size) };
                out.push(base.wrapping_add(off as u32));
            }
        } else {
            let blocks: u64 = 1u64 << (24 - bits as u32);
            for b in 0..blocks {
                let net = base.wrapping_add((b as u32) << 8);
                for _ in 0..per24.min(254) {
                    out.push(net.wrapping_add(1 + rng.below(254) as u32));
                }
            }
        }
    }
    out.sort_unstable();
    out.dedup();
    rng.shuffle(&mut out);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn opts_parse() {
        let a: Vec<String> = ["--port", "443", "--cidr", "1.0.0.0/24", "--cidr", "2.0.0.0/24", "x.com", "y.com"]
            .iter().map(|s| s.to_string()).collect();
        let o = Opts::parse(&a);
        assert_eq!(o.u64("port", 0), 443);
        assert_eq!(o.all("cidr").len(), 2);
        assert_eq!(o.rest, vec!["x.com", "y.com"]);
        assert_eq!(o.u64("missing", 7), 7);
    }

    #[test]
    fn v4_roundtrip() {
        assert_eq!(parse_v4("104.16.0.1"), Some(0x6810_0001));
        assert_eq!(v4_str(0x6810_0001), "104.16.0.1");
        assert_eq!(parse_v4("256.1.1.1"), None);
        assert_eq!(parse_v4("1.2.3"), None);
    }

    #[test]
    fn cidr_and_sample() {
        assert_eq!(parse_cidr("104.16.5.9/13"), Some((0x6810_0000, 13)));
        let mut r = Rng::with_seed(42);
        // /22 = 4 بلوكات /24 → 4 عناوين، كلها جوه النطاق ومش .0 ولا .255
        let s = sample(&[(parse_v4("103.21.244.0").unwrap(), 22)], 1, &mut r);
        assert_eq!(s.len(), 4);
        for ip in &s {
            assert_eq!(ip & 0xFFFF_FC00, parse_v4("103.21.244.0").unwrap());
            let last = ip & 0xFF;
            assert!((1..=254).contains(&last));
        }
        let one = sample(&[(parse_v4("127.0.0.1").unwrap(), 32)], 1, &mut r);
        assert_eq!(one, vec![parse_v4("127.0.0.1").unwrap()]);
    }

    #[test]
    fn json_escape() {
        assert_eq!(esc("a\"b\\c\n"), "a\\\"b\\\\c\\n");
    }
}
