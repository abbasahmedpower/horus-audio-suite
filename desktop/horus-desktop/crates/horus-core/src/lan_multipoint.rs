//! Real LAN Multipoint Discovery & Smart Audio Handoff Protocol (std-only).
//! Pairs with Android `HorusLanMultipointEngine` over UDP port 47821 and TCP port 47822.
//! Security (S1): Bounded TCP line reads (4 KiB), private-LAN IP enforcement, and
//! HMAC-SHA256 + timestamp freshness authentication on HANDOFF_REQUEST.

use std::io::{BufRead, BufReader, Read, Write};
use std::net::{IpAddr, TcpListener, TcpStream, UdpSocket};
use std::time::{Duration, SystemTime, UNIX_EPOCH};

pub const DEFAULT_UDP_PORT: u16 = 47821;
pub const DEFAULT_TCP_PORT: u16 = 47822;
pub const MAX_TCP_LINE_BYTES: u64 = 4096;
pub const HANDOFF_WINDOW_SEC: i64 = 30;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LanPeerBeacon {
    pub peer_id: String,
    pub host_name: String,
    pub platform: String,
    pub tcp_port: u16,
    pub headset: String,
    pub audio_active: bool,
}

impl LanPeerBeacon {
    pub fn to_json_line(&self) -> String {
        format!(
            r#"{{"type":"HORUS_BEACON","peerId":"{}","hostName":"{}","platform":"{}","tcpPort":{},"headset":"{}","audioActive":{}}}"#,
            escape_json(&self.peer_id),
            escape_json(&self.host_name),
            escape_json(&self.platform),
            self.tcp_port,
            escape_json(&self.headset),
            self.audio_active
        )
    }
}

pub fn is_allowed_lan_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v4) => {
            v4.is_loopback() || v4.is_private() || v4.is_link_local()
        }
        IpAddr::V6(v6) => {
            let seg0 = v6.segments()[0];
            v6.is_loopback()
                || (seg0 & 0xfe00) == 0xfc00 // fc00::/7 ULA
                || (seg0 & 0xffc0) == 0xfe80 // fe80::/10 link-local
        }
    }
}

fn now_epoch_sec() -> i64 {
    SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs() as i64)
        .unwrap_or(0)
}

/// Pure-std SHA-256 (FIPS 180-4) for zero-dependency HMAC-SHA256 interoperability with Android.
fn sha256(data: &[u8]) -> [u8; 32] {
    const K: [u32; 64] = [
        0x428a2f98, 0x71374491, 0xb5c0fbcf, 0xe9b5dba5, 0x3956c25b, 0x59f111f1, 0x923f82a4,
        0xab1c5ed5, 0xd807aa98, 0x12835b01, 0x243185be, 0x550c7dc3, 0x72be5d74, 0x80deb1fe,
        0x9bdc06a7, 0xc19bf174, 0xe49b69c1, 0xefbe4786, 0x0fc19dc6, 0x240ca1cc, 0x2de92c6f,
        0x4a7484aa, 0x5cb0a9dc, 0x76f988da, 0x983e5152, 0xa831c66d, 0xb00327c8, 0xbf597fc7,
        0xc6e00bf3, 0xd5a79147, 0x06ca6351, 0x14292967, 0x27b70a85, 0x2e1b2138, 0x4d2c6dfc,
        0x53380d13, 0x650a7354, 0x766a0abb, 0x81c2c92e, 0x92722c85, 0xa2bfe8a1, 0xa81a664b,
        0xc24b8b70, 0xc76c51a3, 0xd192e819, 0xd6990624, 0xf40e3585, 0x106aa070, 0x19a4c116,
        0x1e376c08, 0x2748774c, 0x34b0bcb5, 0x391c0cb3, 0x4ed8aa4a, 0x5b9cca4f, 0x682e6ff3,
        0x748f82ee, 0x78a5636f, 0x84c87814, 0x8cc70208, 0x90befffa, 0xa4506ceb, 0xbef9a3f7,
        0xc67178f2,
    ];
    let mut h: [u32; 8] = [
        0x6a09e667, 0xbb67ae85, 0x3c6ef372, 0xa54ff53a, 0x510e527f, 0x9b05688c, 0x1f83d9ab,
        0x5be0cd19,
    ];
    let bit_len = (data.len() as u64) * 8;
    let mut msg = Vec::with_capacity(data.len() + 72);
    msg.extend_from_slice(data);
    msg.push(0x80);
    while (msg.len() % 64) != 56 {
        msg.push(0);
    }
    msg.extend_from_slice(&bit_len.to_be_bytes());

    for chunk in msg.chunks_exact(64) {
        let mut w = [0u32; 64];
        for i in 0..16 {
            w[i] = u32::from_be_bytes([
                chunk[i * 4],
                chunk[i * 4 + 1],
                chunk[i * 4 + 2],
                chunk[i * 4 + 3],
            ]);
        }
        for i in 16..64 {
            let s0 = w[i - 15].rotate_right(7) ^ w[i - 15].rotate_right(18) ^ (w[i - 15] >> 3);
            let s1 = w[i - 2].rotate_right(17) ^ w[i - 2].rotate_right(19) ^ (w[i - 2] >> 10);
            w[i] = w[i - 16]
                .wrapping_add(s0)
                .wrapping_add(w[i - 7])
                .wrapping_add(s1);
        }
        let [mut a, mut b, mut c, mut d, mut e, mut f, mut g, mut hh] = h;
        for i in 0..64 {
            let s1 = e.rotate_right(6) ^ e.rotate_right(11) ^ e.rotate_right(25);
            let ch = (e & f) ^ ((!e) & g);
            let t1 = hh
                .wrapping_add(s1)
                .wrapping_add(ch)
                .wrapping_add(K[i])
                .wrapping_add(w[i]);
            let s0 = a.rotate_right(2) ^ a.rotate_right(13) ^ a.rotate_right(22);
            let maj = (a & b) ^ (a & c) ^ (b & c);
            let t2 = s0.wrapping_add(maj);
            hh = g;
            g = f;
            f = e;
            e = d.wrapping_add(t1);
            d = c;
            c = b;
            b = a;
            a = t1.wrapping_add(t2);
        }
        h[0] = h[0].wrapping_add(a);
        h[1] = h[1].wrapping_add(b);
        h[2] = h[2].wrapping_add(c);
        h[3] = h[3].wrapping_add(d);
        h[4] = h[4].wrapping_add(e);
        h[5] = h[5].wrapping_add(f);
        h[6] = h[6].wrapping_add(g);
        h[7] = h[7].wrapping_add(hh);
    }
    let mut out = [0u8; 32];
    for (i, word) in h.iter().enumerate() {
        out[i * 4..i * 4 + 4].copy_from_slice(&word.to_be_bytes());
    }
    out
}

pub fn hmac_sha256_hex(key: &str, message: &str) -> String {
    let mut key_block = [0u8; 64];
    let kbytes = key.as_bytes();
    if kbytes.len() > 64 {
        key_block[..32].copy_from_slice(&sha256(kbytes));
    } else {
        key_block[..kbytes.len()].copy_from_slice(kbytes);
    }
    let mut inner = Vec::with_capacity(64 + message.len());
    for &b in &key_block {
        inner.push(b ^ 0x36);
    }
    inner.extend_from_slice(message.as_bytes());
    let inner_hash = sha256(&inner);

    let mut outer = [0u8; 96];
    for (i, &b) in key_block.iter().enumerate() {
        outer[i] = b ^ 0x5c;
    }
    outer[64..].copy_from_slice(&inner_hash);
    let mac = sha256(&outer);
    let mut hex = String::with_capacity(64);
    for b in mac {
        use std::fmt::Write as _;
        let _ = write!(&mut hex, "{b:02x}");
    }
    hex
}

fn constant_time_eq(a: &str, b: &str) -> bool {
    let ab = a.as_bytes();
    let bb = b.as_bytes();
    if ab.len() != bb.len() {
        return false;
    }
    let mut diff = 0u8;
    for (&x, &y) in ab.iter().zip(bb.iter()) {
        diff |= x ^ y;
    }
    diff == 0
}

pub fn compute_handoff_mac(
    shared_token: &str,
    from_peer_id: &str,
    from_host: &str,
    target_headset: &str,
    timestamp_sec: i64,
) -> String {
    let payload = format!("{from_peer_id}|{from_host}|{target_headset}|{timestamp_sec}");
    hmac_sha256_hex(shared_token, &payload)
}

pub fn verify_handoff_mac(
    shared_token: &str,
    from_peer_id: &str,
    from_host: &str,
    target_headset: &str,
    timestamp_sec: i64,
    provided_mac_hex: &str,
    now_sec: i64,
) -> bool {
    if shared_token.is_empty() || provided_mac_hex.is_empty() {
        return false;
    }
    if (now_sec - timestamp_sec).abs() > HANDOFF_WINDOW_SEC {
        return false;
    }
    let expected = compute_handoff_mac(
        shared_token,
        from_peer_id,
        from_host,
        target_headset,
        timestamp_sec,
    );
    constant_time_eq(&expected, &provided_mac_hex.to_ascii_lowercase())
}

pub fn build_handoff_request_authenticated(
    from_peer_id: &str,
    from_host: &str,
    target_headset: &str,
    shared_token: &str,
    timestamp_sec: i64,
) -> String {
    let mac = if shared_token.is_empty() {
        String::new()
    } else {
        compute_handoff_mac(
            shared_token,
            from_peer_id,
            from_host,
            target_headset,
            timestamp_sec,
        )
    };
    format!(
        r#"{{"type":"HANDOFF_REQUEST","fromPeerId":"{}","fromHost":"{}","targetHeadset":"{}","ts":{},"mac":"{}"}}"#,
        escape_json(from_peer_id),
        escape_json(from_host),
        escape_json(target_headset),
        timestamp_sec,
        escape_json(&mac)
    )
}

pub fn build_handoff_request(from_peer_id: &str, from_host: &str, target_headset: &str) -> String {
    build_handoff_request_authenticated(from_peer_id, from_host, target_headset, "", now_epoch_sec())
}

pub fn build_handoff_ack(accepted: bool, message: &str) -> String {
    format!(
        r#"{{"type":"HANDOFF_ACK","accepted":{},"message":"{}"}}"#,
        accepted,
        escape_json(message)
    )
}

pub fn send_udp_beacon(beacon: &LanPeerBeacon, target_addr: &str) -> std::io::Result<usize> {
    let sock = UdpSocket::bind("0.0.0.0:0")?;
    sock.set_broadcast(true)?;
    sock.send_to(beacon.to_json_line().as_bytes(), target_addr)
}

fn read_line_bounded<R: Read>(reader: R) -> std::io::Result<String> {
    let mut limited = BufReader::new(reader.take(MAX_TCP_LINE_BYTES + 1));
    let mut line = String::new();
    limited.read_line(&mut line)?;
    if line.len() as u64 > MAX_TCP_LINE_BYTES {
        return Err(std::io::Error::new(
            std::io::ErrorKind::InvalidData,
            "TCP control line exceeded 4096-byte safety cap",
        ));
    }
    Ok(line)
}

fn extract_json_str<'a>(line: &'a str, key: &str) -> Option<&'a str> {
    let needle = format!(r#""{key}":""#);
    let start = line.find(&needle)? + needle.len();
    let rest = &line[start..];
    let end = rest.find('"')?;
    Some(&rest[..end])
}

fn extract_json_i64(line: &str, key: &str) -> Option<i64> {
    let needle = format!(r#""{key}":"#);
    let start = line.find(&needle)? + needle.len();
    let rest = line[start..].trim_start();
    let end = rest
        .find(|c: char| !c.is_ascii_digit() && c != '-')
        .unwrap_or(rest.len());
    rest[..end].parse::<i64>().ok()
}

pub fn send_tcp_handoff_request_with_token(
    target_addr: &str,
    from_peer_id: &str,
    from_host: &str,
    target_headset: &str,
    shared_token: &str,
) -> std::io::Result<String> {
    let mut stream = TcpStream::connect(target_addr)?;
    if let Ok(peer) = stream.peer_addr() {
        if !is_allowed_lan_ip(peer.ip()) {
            return Err(std::io::Error::new(
                std::io::ErrorKind::PermissionDenied,
                "Rejected non-LAN peer IP",
            ));
        }
    }
    stream.set_read_timeout(Some(Duration::from_secs(3)))?;
    stream.set_write_timeout(Some(Duration::from_secs(3)))?;
    let req = build_handoff_request_authenticated(
        from_peer_id,
        from_host,
        target_headset,
        shared_token,
        now_epoch_sec(),
    );
    writeln!(stream, "{req}")?;
    stream.flush()?;
    let reply = read_line_bounded(stream)?;
    Ok(reply.trim().to_string())
}

pub fn send_tcp_handoff_request(
    target_addr: &str,
    from_peer_id: &str,
    from_host: &str,
    target_headset: &str,
) -> std::io::Result<String> {
    send_tcp_handoff_request_with_token(target_addr, from_peer_id, from_host, target_headset, "")
}

pub fn handle_single_tcp_request_with_token(
    listener: &TcpListener,
    shared_token: &str,
) -> std::io::Result<String> {
    let (mut stream, peer_addr) = listener.accept()?;
    if !is_allowed_lan_ip(peer_addr.ip()) {
        return Err(std::io::Error::new(
            std::io::ErrorKind::PermissionDenied,
            "Rejected non-LAN peer IP",
        ));
    }
    stream.set_read_timeout(Some(Duration::from_secs(3)))?;
    let line = read_line_bounded(stream.try_clone()?)?;
    let ack = if line.contains("\"HANDOFF_REQUEST\"") {
        let from_peer = extract_json_str(&line, "fromPeerId").unwrap_or("");
        let from_host = extract_json_str(&line, "fromHost").unwrap_or("");
        let headset = extract_json_str(&line, "targetHeadset").unwrap_or("");
        let ts = extract_json_i64(&line, "ts").unwrap_or(0);
        let mac = extract_json_str(&line, "mac").unwrap_or("");
        if verify_handoff_mac(
            shared_token,
            from_peer,
            from_host,
            headset,
            ts,
            mac,
            now_epoch_sec(),
        ) {
            build_handoff_ack(true, "PC audio route released")
        } else {
            build_handoff_ack(false, "Authentication required")
        }
    } else {
        r#"{"type":"PONG"}"#.to_string()
    };
    writeln!(stream, "{ack}")?;
    stream.flush()?;
    Ok(line.trim().to_string())
}

pub fn handle_single_tcp_request(listener: &TcpListener) -> std::io::Result<String> {
    handle_single_tcp_request_with_token(listener, "")
}

fn escape_json(input: &str) -> String {
    input
        .replace('\\', "\\\\")
        .replace('"', "\\\"")
        .replace('\n', " ")
        .replace('\r', " ")
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tcp_handoff_loopback_roundtrip() {
        let token = "horus-test-pairing-token-32bytes";
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let addr = listener.local_addr().expect("local addr").to_string();
        let handle = std::thread::spawn(move || handle_single_tcp_request_with_token(&listener, token));

        let reply = send_tcp_handoff_request_with_token(
            &addr,
            "phone-1",
            "Redmi Note 13 Pro",
            "Redmi Buds 4 Lite",
            token,
        )
        .expect("send handoff");
        assert!(reply.contains("\"HANDOFF_ACK\""));
        assert!(reply.contains("\"accepted\":true"));
        let received = handle.join().expect("join").expect("server ok");
        assert!(received.contains("\"HANDOFF_REQUEST\""));
    }

    #[test]
    fn unauthenticated_tcp_handoff_is_rejected() {
        let listener = TcpListener::bind("127.0.0.1:0").expect("bind loopback");
        let addr = listener.local_addr().expect("local addr").to_string();
        let handle = std::thread::spawn(move || {
            handle_single_tcp_request_with_token(&listener, "expected-secret-token")
        });

        let reply = send_tcp_handoff_request_with_token(
            &addr,
            "rogue-peer",
            "Attacker",
            "Redmi Buds 4 Lite",
            "wrong-token",
        )
        .expect("send handoff");
        assert!(reply.contains("\"accepted\":false"));
        assert!(reply.contains("Authentication required"));
        let _ = handle.join().expect("join").expect("server ok");
    }

    #[test]
    fn non_lan_ip_rejected() {
        assert!(is_allowed_lan_ip("192.168.1.42".parse().unwrap()));
        assert!(is_allowed_lan_ip("10.0.0.5".parse().unwrap()));
        assert!(is_allowed_lan_ip("127.0.0.1".parse().unwrap()));
        assert!(!is_allowed_lan_ip("8.8.8.8".parse().unwrap()));
    }
}
