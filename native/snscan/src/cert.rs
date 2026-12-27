//! التأكد من شهادة الخادم: السلسلة لحد جذر معروف (rustls-webpki) + الاسم + توقيع المصافحة. الجذور بتتقري من أندرويد نفسه
//! (مفيش قايمة جوه البرنامج)، والتوقيعات من RustCrypto. أسرار؟ مفيش — كله مفاتيح عامة.

use rsa::{pkcs1v15::Pkcs1v15Sign, pss::Pss, BoxedUint, PublicKey};
use rustls_pki_types::{alg_id, pem::PemObject, AlgorithmIdentifier, CertificateDer, InvalidSignature, ServerName,
                       SignatureVerificationAlgorithm, TrustAnchor, UnixTime};
use sha2::{Digest, Sha256, Sha384, Sha512};
use std::collections::HashSet;
use std::sync::Mutex;
use webpki::{anchor_from_trusted_cert, EndEntityCert, KeyUsage};

const ANDROID_CA: [&str; 2] = ["/apex/com.android.conscrypt/cacerts", "/system/etc/security/cacerts"];

#[derive(Debug, Clone, Copy)]
enum Kind { P256S256, P256S384, P384S256, P384S384, Rsa256, Rsa384, Rsa512, Pss256, Pss384, Pss512 }

#[derive(Debug)]
struct Alg(Kind);

/// RSAPublicKey ::= SEQUENCE { n INTEGER, e INTEGER } — DER
fn rsa_key(der: &[u8]) -> Option<PublicKey> {
    fn tlv(b: &[u8], tag: u8) -> Option<(&[u8], &[u8])> {
        let (&t, r) = b.split_first()?;
        let (&l, r) = r.split_first()?;
        if t != tag { return None; }
        let (len, r) = if l < 0x80 { (l as usize, r) } else {
            let k = (l & 0x7F) as usize;
            if k == 0 || k > 2 || r.len() < k { return None; }
            (r[..k].iter().fold(0usize, |a, x| (a << 8) | *x as usize), &r[k..])
        };
        if r.len() < len { return None; }
        Some((&r[..len], &r[len..]))
    }
    let (seq, _) = tlv(der, 0x30)?;
    let (n, rest) = tlv(seq, 0x02)?;
    let (e, _) = tlv(rest, 0x02)?;
    PublicKey::new(BoxedUint::from_be_slice_vartime(n), BoxedUint::from_be_slice_vartime(e)).ok()
}

impl SignatureVerificationAlgorithm for Alg {
    fn verify_signature(&self, key: &[u8], msg: &[u8], sig: &[u8]) -> Result<(), InvalidSignature> {
        use rsa::signature::hazmat::PrehashVerifier;
        let h = match self.0 {
            Kind::P256S256 | Kind::P384S256 | Kind::Rsa256 | Kind::Pss256 => Sha256::digest(msg).to_vec(),
            Kind::P256S384 | Kind::P384S384 | Kind::Rsa384 | Kind::Pss384 => Sha384::digest(msg).to_vec(),
            Kind::Rsa512 | Kind::Pss512 => Sha512::digest(msg).to_vec(),
        };
        let rsa = |ok: &dyn Fn(PublicKey) -> bool| rsa_key(key).is_some_and(ok);
        let ok = match self.0 {
            Kind::P256S256 | Kind::P256S384 => (|| {
                let k = p256::ecdsa::VerifyingKey::from_sec1_bytes(key).ok()?;
                k.verify_prehash(&h, &p256::ecdsa::Signature::from_der(sig).ok()?).ok()
            })().is_some(),
            Kind::P384S256 | Kind::P384S384 => (|| {
                let k = p384::ecdsa::VerifyingKey::from_sec1_bytes(key).ok()?;
                k.verify_prehash(&h, &p384::ecdsa::Signature::from_der(sig).ok()?).ok()
            })().is_some(),
            Kind::Rsa256 => rsa(&|k| k.verify(Pkcs1v15Sign::new::<Sha256>(), &h, sig).is_ok()),
            Kind::Rsa384 => rsa(&|k| k.verify(Pkcs1v15Sign::new::<Sha384>(), &h, sig).is_ok()),
            Kind::Rsa512 => rsa(&|k| k.verify(Pkcs1v15Sign::new::<Sha512>(), &h, sig).is_ok()),
            Kind::Pss256 => rsa(&|k| k.verify(Pss::<Sha256>::new(), &h, sig).is_ok()),
            Kind::Pss384 => rsa(&|k| k.verify(Pss::<Sha384>::new(), &h, sig).is_ok()),
            Kind::Pss512 => rsa(&|k| k.verify(Pss::<Sha512>::new(), &h, sig).is_ok()),
        };
        if ok { Ok(()) } else { Err(InvalidSignature) }
    }

    fn public_key_alg_id(&self) -> AlgorithmIdentifier {
        match self.0 {
            Kind::P256S256 | Kind::P256S384 => alg_id::ECDSA_P256,
            Kind::P384S256 | Kind::P384S384 => alg_id::ECDSA_P384,
            _ => alg_id::RSA_ENCRYPTION,
        }
    }

    fn signature_alg_id(&self) -> AlgorithmIdentifier {
        match self.0 {
            Kind::P256S256 | Kind::P384S256 => alg_id::ECDSA_SHA256,
            Kind::P256S384 | Kind::P384S384 => alg_id::ECDSA_SHA384,
            Kind::Rsa256 => alg_id::RSA_PKCS1_SHA256,
            Kind::Rsa384 => alg_id::RSA_PKCS1_SHA384,
            Kind::Rsa512 => alg_id::RSA_PKCS1_SHA512,
            Kind::Pss256 => alg_id::RSA_PSS_SHA256,
            Kind::Pss384 => alg_id::RSA_PSS_SHA384,
            Kind::Pss512 => alg_id::RSA_PSS_SHA512,
        }
    }
}

const ALGS: [&dyn SignatureVerificationAlgorithm; 10] = [
    &Alg(Kind::P256S256), &Alg(Kind::P256S384), &Alg(Kind::P384S256), &Alg(Kind::P384S384), &Alg(Kind::Rsa256),
    &Alg(Kind::Rsa384), &Alg(Kind::Rsa512), &Alg(Kind::Pss256), &Alg(Kind::Pss384), &Alg(Kind::Pss512)];

pub struct Roots {
    anchors: Vec<TrustAnchor<'static>>,
    /// سلاسل اتأكدنا منها في التشغيلة دي — نفس الشهادة بترجع من كل عناوين Cloudflare، فالحساب مرة واحدة
    seen: Mutex<HashSet<[u8; 32]>>,
}

impl Roots {
    pub fn none() -> Roots { Roots { anchors: Vec::new(), seen: Mutex::new(HashSet::new()) } }

    /// [files] = ملفات PEM (للمعمل)؛ فاضي = جذور أندرويد
    pub fn load(files: &[String]) -> Roots {
        let mut paths: Vec<std::path::PathBuf> = files.iter().map(Into::into).collect();
        if paths.is_empty() {
            for d in ANDROID_CA {
                paths = std::fs::read_dir(d).map(|r| r.flatten().map(|e| e.path()).collect()).unwrap_or_default();
                if !paths.is_empty() { break; }
            }
        }
        let mut anchors = Vec::new();
        for p in paths {
            let Ok(b) = std::fs::read(&p) else { continue };
            for c in CertificateDer::pem_slice_iter(&b).flatten() {
                if let Ok(a) = anchor_from_trusted_cert(&c) { anchors.push(a.to_owned()); }
            }
        }
        Roots { anchors, seen: Mutex::new(HashSet::new()) }
    }

    pub fn len(&self) -> usize { self.anchors.len() }

    /// السلسلة ([certs]: شهادة الخادم الأول) صالحة لـ [name] دلوقتي؟
    pub fn verify(&self, name: &str, certs: &[Vec<u8>]) -> Result<(), String> { self.verify_at(name, certs, UnixTime::now()) }

    fn verify_at(&self, name: &str, certs: &[Vec<u8>], now: UnixTime) -> Result<(), String> {
        let (leaf, rest) = certs.split_first().ok_or("no certificate")?;
        let mut h = Sha256::new();
        h.update(name.as_bytes());
        for c in certs { h.update((c.len() as u32).to_be_bytes()); h.update(c); }
        let id: [u8; 32] = h.finalize().into();
        if self.seen.lock().is_ok_and(|s| s.contains(&id)) { return Ok(()); }
        let leaf = CertificateDer::from(leaf.as_slice());
        let rest: Vec<CertificateDer> = rest.iter().map(|c| CertificateDer::from(c.as_slice())).collect();
        let ee = EndEntityCert::try_from(&leaf).map_err(|e| format!("{e:?}"))?;
        let sn = ServerName::try_from(name).map_err(|_| "bad name".to_string())?;
        ee.verify_is_valid_for_subject_name(&sn).map_err(|_| "certificate is for another name".to_string())?;
        ee.verify_for_usage(&ALGS, &self.anchors, &rest, now, KeyUsage::server_auth(), None, None).map_err(|e| format!("{e:?}"))?;
        if let Ok(mut s) = self.seen.lock() { s.insert(id); }
        Ok(())
    }
}

/// توقيع CertificateVerify بمفتاح شهادة الخادم ([scheme] = كود TLS)
pub fn signed_by(leaf: &[u8], scheme: u16, msg: &[u8], sig: &[u8]) -> bool {
    let alg = match scheme {
        0x0403 => Kind::P256S256,
        0x0503 => Kind::P384S384,
        0x0804 => Kind::Pss256,
        0x0805 => Kind::Pss384,
        0x0806 => Kind::Pss512,
        _ => return false,
    };
    let der = CertificateDer::from(leaf);
    EndEntityCert::try_from(&der).is_ok_and(|c| c.verify_signature(&Alg(alg), msg, sig).is_ok())
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::tls13::tests::Pki;
    use std::process::Command;
    use std::time::Duration;

    /// الاسم والسلسلة والتاريخ ونوع الشهادة — كل واحد لوحده كفاية للرفض
    #[test]
    fn chain_name_date_and_usage() {
        let p256 = ["-algorithm", "EC", "-pkeyopt", "ec_paramgen_curve:P-256"];
        let (p, other) = (Pki::new("chain", "DNS:a.example", &p256), Pki::new("chain2", "DNS:a.example", &p256));
        let der = |p: &Pki, f: &str| vec![CertificateDer::from_pem_file(p.dir.join(f)).unwrap().to_vec()];
        // شهادة بتوقّع نفسها، وشهادة عميل بنفس الاسم من نفس الجهة
        let sh = |a: &[&str]| assert!(Command::new("openssl").current_dir(&p.dir).args(a).output().unwrap().status.success());
        sh(&["req", "-x509", "-new", "-key", "leaf.key", "-days", "2", "-subj", "/CN=a.example", "-addext", "subjectAltName=DNS:a.example", "-out", "self.pem"]);
        std::fs::write(p.dir.join("ext2"), "basicConstraints=CA:FALSE\nextendedKeyUsage=clientAuth\nsubjectAltName=DNS:a.example\n").unwrap();
        sh(&["x509", "-req", "-in", "leaf.csr", "-CA", "ca.pem", "-CAkey", "ca.key", "-set_serial", "9", "-sha256", "-days", "2", "-extfile", "ext2", "-out", "client.pem"]);
        // خذ وقت المقارنة بعد إصدار جميع الشهادات كي يختبر رفض شهادة العميل نوعها فعلاً.
        let (roots, now, day) = (p.roots(), UnixTime::now(), 86_400);
        let at = |d: i64| UnixTime::since_unix_epoch(Duration::from_secs((now.as_secs() as i64 + d * day) as u64));
        let leaf = der(&p, "leaf.pem");
        let err = |r: Result<(), String>, w: &str| assert!(r.as_ref().is_err_and(|e| e.contains(w)), "{w}: {r:?}");
        // الرفض قبل القبول: القبول بيتحفظ في الذاكرة
        err(roots.verify_at("b.example", &leaf, now), "another name");
        err(roots.verify_at("a.example", &leaf, at(3)), "Expired");
        err(roots.verify_at("a.example", &leaf, at(-1)), "NotValidYet");
        err(other.roots().verify_at("a.example", &leaf, now), "");   // نفس اسم الجهة بمفتاح تاني
        err(Roots::none().verify_at("a.example", &leaf, now), "UnknownIssuer");
        err(roots.verify_at("a.example", &[], now), "no certificate");
        let mut spoiled = leaf.clone(); let n = spoiled[0].len(); spoiled[0][n - 9] ^= 1;
        err(roots.verify_at("a.example", &spoiled, now), "");
        err(roots.verify_at("a.example", &der(&p, "self.pem"), now), "");
        err(roots.verify_at("a.example", &der(&p, "client.pem"), now), "Eku");
        assert_eq!(roots.verify_at("a.example", &leaf, now), Ok(()));
        err(roots.verify_at("b.example", &leaf, now), "another name");   // المحفوظ للاسم ده بس
    }
}
