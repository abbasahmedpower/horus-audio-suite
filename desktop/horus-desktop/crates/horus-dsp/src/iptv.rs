//! Clean-room IPTV M3U/M3U8 parser, lightweight XMLTV EPG parser,
//! Unicode-safe Arabic/English search engine, reconnect backoff helper,
//! and C ABI FFI exports for HORUS Audio Suite (`horus-core`).

use core::slice;
use std::collections::HashSet;

pub const MAX_PLAYLIST_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_PLAYLIST_LINES: usize = 200_000;
pub const MAX_CHANNELS: usize = 50_000;
pub const MAX_EPG_BYTES: usize = 16 * 1024 * 1024;
pub const MAX_EPG_PROGRAMS: usize = 100_000;
pub const MAX_URL_LEN: usize = 2048;
const MAX_FFI_INPUT_BYTES: usize = MAX_PLAYLIST_BYTES;

fn valid_ffi_bytes(ptr: *const u8, len: usize, cap: usize) -> bool {
    len <= cap && crate::ffi_range_is_valid(ptr, len)
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct IptvChannel {
    pub id: String,
    pub tvg_id: Option<String>,
    pub tvg_name: Option<String>,
    pub tvg_logo: Option<String>,
    pub group_title: String,
    pub title: String,
    pub stream_url: String,
    pub is_favorite: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EpgProgram {
    pub channel_tvg_id: String,
    pub title: String,
    pub start_epoch_sec: i64,
    pub stop_epoch_sec: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct EpgNowNext<'a> {
    pub current: Option<&'a EpgProgram>,
    pub next: Option<&'a EpgProgram>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum StreamConnectionState {
    Idle,
    Connecting,
    Playing,
    Reconnecting { attempt: u32, next_delay_ms: u32 },
    Failed,
}

#[derive(Debug, Clone)]
pub struct ReconnectBackoff {
    base_delay_ms: u32,
    max_delay_ms: u32,
    max_attempts: u32,
    attempts: u32,
    state: StreamConnectionState,
}

impl ReconnectBackoff {
    pub fn new(base_delay_ms: u32, max_delay_ms: u32, max_attempts: u32) -> Self {
        let base = base_delay_ms.max(250);
        let max = max_delay_ms.max(base);
        Self {
            base_delay_ms: base,
            max_delay_ms: max,
            max_attempts: max_attempts.max(1),
            attempts: 0,
            state: StreamConnectionState::Idle,
        }
    }

    pub fn state(&self) -> StreamConnectionState {
        self.state
    }

    pub fn mark_connecting(&mut self) {
        self.state = StreamConnectionState::Connecting;
    }

    pub fn mark_connected(&mut self) {
        self.attempts = 0;
        self.state = StreamConnectionState::Playing;
    }

    /// Computes next exponential reconnect delay or transitions to `Failed` once attempts exhaust.
    pub fn on_disconnect(&mut self) -> Option<u32> {
        if self.attempts >= self.max_attempts {
            self.state = StreamConnectionState::Failed;
            return None;
        }
        self.attempts += 1;
        let delay = compute_backoff_delay_ms(self.attempts, self.base_delay_ms, self.max_delay_ms);
        self.state = StreamConnectionState::Reconnecting {
            attempt: self.attempts,
            next_delay_ms: delay,
        };
        Some(delay)
    }

    pub fn reset(&mut self) {
        self.attempts = 0;
        self.state = StreamConnectionState::Idle;
    }
}

pub fn compute_backoff_delay_ms(attempt: u32, base_delay_ms: u32, max_delay_ms: u32) -> u32 {
    if attempt == 0 {
        return 0;
    }
    let base = base_delay_ms.max(250);
    let max = max_delay_ms.max(base);
    let shift = (attempt - 1).min(20);
    let scaled = base.saturating_mul(1u32 << shift);
    scaled.min(max)
}

/// Validates that a stream URL strictly uses `http://` or `https://` with a safe host
/// and contains no whitespace or ASCII control characters.
pub fn is_safe_stream_url(url: &str) -> bool {
    let trimmed = url.trim();
    if trimmed.is_empty() || trimmed.len() > MAX_URL_LEN {
        return false;
    }
    if trimmed.bytes().any(|b| b <= 0x20 || b == 0x7F) {
        return false;
    }
    let rest = if let Some(r) = trimmed.strip_prefix("http://").or_else(|| {
        if trimmed.len() >= 7 && trimmed[..7].eq_ignore_ascii_case("http://") {
            Some(&trimmed[7..])
        } else {
            None
        }
    }) {
        r
    } else if trimmed.len() >= 8 && trimmed[..8].eq_ignore_ascii_case("https://") {
        &trimmed[8..]
    } else {
        return false;
    };

    let host_port = rest.split(['/', '?', '#']).next().unwrap_or("");
    let host = host_port
        .rsplit('@')
        .next()
        .unwrap_or("")
        .split(':')
        .next()
        .unwrap_or("");
    !host.is_empty() && host != "." && host != ".."
}

/// Normalizes Arabic and English text for tolerant, Unicode-safe search:
/// - Lowercases all Unicode letters
/// - Strips Arabic diacritics (tashkeel) and tatweel (`ـ`)
/// - Normalizes Alef variants (`أ/إ/آ/ٱ` -> `ا`), Teh Marbuta (`ة` -> `ه`),
///   Alef Maksura (`ى` -> `ي`), and hamza carriers (`ئ` -> `ي`, `ؤ` -> `و`)
/// - Collapses repeated whitespace
pub fn normalize_search_text(input: &str) -> String {
    let mut out = String::with_capacity(input.len());
    let mut prev_space = true;

    for ch in input.chars() {
        // Strip Arabic tashkeel / Quranic marks / tatweel
        if matches!(
            ch,
            '\u{0640}'
                | '\u{064B}'..='\u{065F}'
                | '\u{0670}'
                | '\u{06D6}'..='\u{06ED}'
        ) {
            continue;
        }

        let mapped = match ch {
            '\u{0622}' | '\u{0623}' | '\u{0625}' | '\u{0671}' => '\u{0627}', // آ أ إ ٱ -> ا
            '\u{0629}' => '\u{0647}',                                        // ة -> ه
            '\u{0649}' | '\u{0626}' => '\u{064A}',                           // ى ئ -> ي
            '\u{0624}' => '\u{0648}',                                        // ؤ -> و
            other => other,
        };

        if mapped.is_whitespace() {
            if !prev_space {
                out.push(' ');
                prev_space = true;
            }
            continue;
        }

        for lower in mapped.to_lowercase() {
            out.push(lower);
        }
        prev_space = false;
    }

    if out.ends_with(' ') {
        out.pop();
    }
    out
}

/// Extracts key="value" attributes from an `#EXTINF:` line and returns the display title
/// found after the last comma outside double quotes.
fn parse_extinf_line(
    line: &str,
) -> (
    Option<String>,
    Option<String>,
    Option<String>,
    Option<String>,
    Option<String>,
) {
    let mut tvg_id: Option<String> = None;
    let mut tvg_name: Option<String> = None;
    let mut tvg_logo: Option<String> = None;
    let mut group_title: Option<String> = None;

    let bytes = line.as_bytes();
    let mut in_quotes = false;
    let mut last_comma_outside_quotes: Option<usize> = None;

    for (idx, &b) in bytes.iter().enumerate() {
        if b == b'"' {
            in_quotes = !in_quotes;
        } else if b == b',' && !in_quotes {
            last_comma_outside_quotes = Some(idx);
        }
    }

    let (attr_section, title) = match last_comma_outside_quotes {
        Some(pos) => {
            let t = line[pos + 1..].trim();
            (
                &line[..pos],
                if t.is_empty() {
                    None
                } else {
                    Some(t.to_string())
                },
            )
        }
        None => (line, None),
    };

    // Scan `key="value"` pairs safely without regex crates
    let mut cursor = 0usize;
    let attr_bytes = attr_section.as_bytes();
    while cursor < attr_bytes.len() {
        // Find '='
        let Some(eq_rel) = attr_section[cursor..].find('=') else {
            break;
        };
        let eq_pos = cursor + eq_rel;

        // Walk backwards for key token
        let mut key_start = eq_pos;
        while key_start > 0 {
            let b = attr_bytes[key_start - 1];
            if b.is_ascii_alphanumeric() || b == b'-' || b == b'_' {
                key_start -= 1;
            } else {
                break;
            }
        }
        let key = attr_section[key_start..eq_pos].trim();

        let val_start = eq_pos + 1;
        if val_start >= attr_bytes.len() {
            break;
        }

        let (val, next_cursor) = if attr_bytes[val_start] == b'"' {
            if let Some(end_rel) = attr_section[val_start + 1..].find('"') {
                let val_end = val_start + 1 + end_rel;
                (&attr_section[val_start + 1..val_end], val_end + 1)
            } else {
                break;
            }
        } else {
            let end = attr_section[val_start..]
                .find(|c: char| c.is_whitespace())
                .map(|r| val_start + r)
                .unwrap_or(attr_bytes.len());
            (&attr_section[val_start..end], end)
        };

        let cleaned = val.trim();
        if !cleaned.is_empty() {
            if key.eq_ignore_ascii_case("tvg-id") {
                tvg_id = Some(cleaned.to_string());
            } else if key.eq_ignore_ascii_case("tvg-name") {
                tvg_name = Some(cleaned.to_string());
            } else if key.eq_ignore_ascii_case("tvg-logo") {
                if is_safe_stream_url(cleaned) {
                    tvg_logo = Some(cleaned.to_string());
                }
            } else if key.eq_ignore_ascii_case("group-title") {
                group_title = Some(cleaned.to_string());
            }
        }
        cursor = next_cursor;
    }

    (tvg_id, tvg_name, tvg_logo, group_title, title)
}

/// Parses an M3U/M3U8 playlist defensively with strict size/line/channel caps,
/// safe `http`/`https` URL validation, and URL deduplication.
pub fn parse_m3u(raw: &str) -> Vec<IptvChannel> {
    if raw.is_empty() || raw.len() > MAX_PLAYLIST_BYTES {
        return Vec::new();
    }

    let content = raw.strip_prefix('\u{FEFF}').unwrap_or(raw);
    let mut channels = Vec::new();
    let mut seen_urls: HashSet<String> = HashSet::new();

    let mut pending_tvg_id: Option<String> = None;
    let mut pending_tvg_name: Option<String> = None;
    let mut pending_tvg_logo: Option<String> = None;
    let mut pending_group: Option<String> = None;
    let mut pending_title: Option<String> = None;

    for (line_idx, raw_line) in content.lines().enumerate() {
        if line_idx >= MAX_PLAYLIST_LINES || channels.len() >= MAX_CHANNELS {
            break;
        }
        let line = raw_line.trim();
        if line.is_empty() {
            continue;
        }

        if line.len() >= 8 && line[..8].eq_ignore_ascii_case("#EXTINF:") {
            let (id, name, logo, group, title) = parse_extinf_line(line);
            pending_tvg_id = id;
            pending_tvg_name = name;
            pending_tvg_logo = logo;
            pending_group = group;
            pending_title = title;
        } else if line.starts_with('#') {
            continue;
        } else {
            if is_safe_stream_url(line) && seen_urls.insert(line.to_string()) {
                let next_idx = channels.len() + 1;
                let title = pending_title
                    .take()
                    .or_else(|| pending_tvg_name.clone())
                    .unwrap_or_else(|| format!("Channel {next_idx}"));
                let group = pending_group
                    .take()
                    .unwrap_or_else(|| "Uncategorized".to_string());
                let id_prefix = pending_tvg_id.as_deref().unwrap_or("ch");
                channels.push(IptvChannel {
                    id: format!("{id_prefix}_{next_idx}"),
                    tvg_id: pending_tvg_id.take(),
                    tvg_name: pending_tvg_name.take(),
                    tvg_logo: pending_tvg_logo.take(),
                    group_title: group,
                    title,
                    stream_url: line.to_string(),
                    is_favorite: false,
                });
            } else {
                // Reset pending metadata after invalid/duplicate URL line so it cannot bleed into next entry.
                pending_tvg_id = None;
                pending_tvg_name = None;
                pending_tvg_logo = None;
                pending_group = None;
                pending_title = None;
            }
        }
    }

    channels
}

/// Filters channels by optional group, Arabic/English normalized search query, and favorites flag.
pub fn filter_channels<'a>(
    channels: &'a [IptvChannel],
    group_filter: Option<&str>,
    query: &str,
    favorites_only: bool,
) -> Vec<&'a IptvChannel> {
    let norm_query = normalize_search_text(query);
    let group_match = group_filter
        .map(str::trim)
        .filter(|g| !g.is_empty() && !g.eq_ignore_ascii_case("All"));

    channels
        .iter()
        .filter(|ch| {
            if favorites_only && !ch.is_favorite {
                return false;
            }
            if let Some(g) = group_match {
                if ch.group_title != g {
                    return false;
                }
            }
            if norm_query.is_empty() {
                return true;
            }
            let norm_title = normalize_search_text(&ch.title);
            if norm_title.contains(&norm_query) {
                return true;
            }
            let norm_group = normalize_search_text(&ch.group_title);
            if norm_group.contains(&norm_query) {
                return true;
            }
            if let Some(ref tvg_name) = ch.tvg_name {
                if normalize_search_text(tvg_name).contains(&norm_query) {
                    return true;
                }
            }
            false
        })
        .collect()
}

/// Converts a civil UTC date to days since Unix epoch (1970-01-01) using Howard Hinnant's algorithm.
fn days_from_civil(year: i64, month: u32, day: u32) -> i64 {
    let y = year - if month <= 2 { 1 } else { 0 };
    let era = if y >= 0 { y } else { y - 399 } / 400;
    let yoe = (y - era * 400) as u64;
    let m = month as u64;
    let d = day as u64;
    let doy = (153 * (if m > 2 { m - 3 } else { m + 9 }) + 2) / 5 + d - 1;
    let doe = yoe * 365 + yoe / 4 - yoe / 100 + doy;
    era * 146_097 + (doe as i64) - 719_468
}

/// Parses XMLTV timestamps like `20261208180000 +0200` or `20261208180000` into UTC epoch seconds.
pub fn parse_xmltv_timestamp_utc(raw: &str) -> Option<i64> {
    let s = raw.trim();
    if s.len() < 14 {
        return None;
    }
    let year: i64 = s[0..4].parse().ok()?;
    let month: u32 = s[4..6].parse().ok()?;
    let day: u32 = s[6..8].parse().ok()?;
    let hour: i64 = s[8..10].parse().ok()?;
    let minute: i64 = s[10..12].parse().ok()?;
    let second: i64 = s[12..14].parse().ok()?;

    if !(1..=12).contains(&month)
        || !(1..=31).contains(&day)
        || hour > 23
        || minute > 59
        || second > 60
    {
        return None;
    }

    let days = days_from_civil(year, month, day);
    let mut epoch = days * 86_400 + hour * 3600 + minute * 60 + second;

    let tz = s[14..].trim();
    if tz.len() >= 5 && (tz.starts_with('+') || tz.starts_with('-')) {
        let sign: i64 = if tz.starts_with('+') { 1 } else { -1 };
        if let (Ok(tz_h), Ok(tz_m)) = (tz[1..3].parse::<i64>(), tz[3..5].parse::<i64>()) {
            // Subtract local offset to obtain UTC
            epoch -= sign * (tz_h * 3600 + tz_m * 60);
        }
    }
    Some(epoch)
}

fn unescape_xml_entities(text: &str) -> String {
    text.replace("&amp;", "&")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
}

fn extract_xml_attr<'a>(tag_header: &'a str, attr_name: &str) -> Option<&'a str> {
    let needle = format!("{attr_name}=\"");
    let start = tag_header.find(&needle)? + needle.len();
    let end = tag_header[start..].find('"')? + start;
    Some(&tag_header[start..end])
}

/// Lightweight, bounded XMLTV EPG parser (zero external XML dependencies).
pub fn parse_xmltv_epg(xml: &str) -> Vec<EpgProgram> {
    if xml.is_empty() || xml.len() > MAX_EPG_BYTES {
        return Vec::new();
    }

    let mut programs = Vec::new();
    let mut cursor = 0usize;

    while cursor < xml.len() && programs.len() < MAX_EPG_PROGRAMS {
        let Some(open_rel) = xml[cursor..].find("<programme") else {
            break;
        };
        let open_pos = cursor + open_rel;
        let Some(tag_end_rel) = xml[open_pos..].find('>') else {
            break;
        };
        let tag_end = open_pos + tag_end_rel;
        let header = &xml[open_pos..=tag_end];

        let Some(close_rel) = xml[tag_end + 1..].find("</programme>") else {
            break;
        };
        let close_pos = tag_end + 1 + close_rel;
        let body = &xml[tag_end + 1..close_pos];
        cursor = close_pos + "</programme>".len();

        let Some(channel_id) = extract_xml_attr(header, "channel") else {
            continue;
        };
        let Some(start_raw) = extract_xml_attr(header, "start") else {
            continue;
        };
        let Some(stop_raw) = extract_xml_attr(header, "stop") else {
            continue;
        };
        let (Some(start_sec), Some(stop_sec)) = (
            parse_xmltv_timestamp_utc(start_raw),
            parse_xmltv_timestamp_utc(stop_raw),
        ) else {
            continue;
        };
        if stop_sec <= start_sec {
            continue;
        }

        let Some(title_open_rel) = body.find("<title") else {
            continue;
        };
        let Some(title_gt_rel) = body[title_open_rel..].find('>') else {
            continue;
        };
        let title_text_start = title_open_rel + title_gt_rel + 1;
        let Some(title_close_rel) = body[title_text_start..].find("</title>") else {
            continue;
        };
        let title = unescape_xml_entities(
            body[title_text_start..title_text_start + title_close_rel].trim(),
        );
        if title.is_empty() {
            continue;
        }

        programs.push(EpgProgram {
            channel_tvg_id: channel_id.trim().to_string(),
            title,
            start_epoch_sec: start_sec,
            stop_epoch_sec: stop_sec,
        });
    }

    programs.sort_by_key(|p| p.start_epoch_sec);
    programs
}

/// Finds the currently airing and next upcoming program for a channel `tvg-id` at `now_epoch_sec`.
pub fn find_current_and_next_program<'a>(
    programs: &'a [EpgProgram],
    tvg_id: &str,
    now_epoch_sec: i64,
) -> EpgNowNext<'a> {
    let mut current: Option<&'a EpgProgram> = None;
    let mut next: Option<&'a EpgProgram> = None;

    for prog in programs {
        if prog.channel_tvg_id != tvg_id {
            continue;
        }
        if prog.start_epoch_sec <= now_epoch_sec && now_epoch_sec < prog.stop_epoch_sec {
            current = Some(prog);
        } else if prog.start_epoch_sec >= now_epoch_sec {
            match next {
                None => next = Some(prog),
                Some(existing) if prog.start_epoch_sec < existing.start_epoch_sec => {
                    next = Some(prog)
                }
                _ => {}
            }
        }
    }

    EpgNowNext { current, next }
}

// ============================================================================
// C ABI FFI Exports (Cross-Platform Android JNI / Windows / Linux Reuse)
// ============================================================================

/// Returns `1` if `url_ptr[0..url_len]` is a safe `http://` or `https://` stream URL,
/// `0` if unsafe, or `-1` on invalid pointer / non-UTF8 input.
///
/// # Safety
/// `url_ptr` must be valid for reading `url_len` bytes and remain live for the duration of the call.
/// Runtime checks enforce non-nullness, address bounds, and the 2048-byte URL cap; allocation
/// validity and lifetime remain caller contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_iptv_is_safe_stream_url(url_ptr: *const u8, url_len: usize) -> i32 {
    if !valid_ffi_bytes(url_ptr, url_len, MAX_URL_LEN) {
        return -1;
    }
    let bytes = slice::from_raw_parts(url_ptr, url_len);
    match core::str::from_utf8(bytes) {
        Ok(s) => i32::from(is_safe_stream_url(s)),
        Err(_) => -1,
    }
}

/// Parses an M3U UTF-8 buffer and returns the number of valid deduplicated channels,
/// or a negative error code on invalid pointers / UTF-8.
///
/// # Safety
/// `data_ptr` must be valid for reading `data_len` bytes and remain live for the duration of the call.
/// Runtime checks enforce non-nullness, address bounds, and the 16 MiB input cap; allocation
/// validity and lifetime remain caller contracts.
#[no_mangle]
pub unsafe extern "C" fn horus_iptv_parse_m3u_count(data_ptr: *const u8, data_len: usize) -> i32 {
    if !valid_ffi_bytes(data_ptr, data_len, MAX_FFI_INPUT_BYTES) {
        return -1;
    }
    let bytes = slice::from_raw_parts(data_ptr, data_len);
    match core::str::from_utf8(bytes) {
        Ok(s) => parse_m3u(s).len().min(i32::MAX as usize) as i32,
        Err(_) => -2,
    }
}

/// Computes exponential reconnect backoff delay in milliseconds without pointer or ownership contracts.
#[no_mangle]
pub extern "C" fn horus_iptv_next_backoff_ms(attempt: u32, base_ms: u32, max_ms: u32) -> u32 {
    compute_backoff_delay_ms(attempt, base_ms, max_ms)
}

/// Normalizes an Arabic/English UTF-8 query string into `out_ptr[0..out_cap]`.
/// Returns number of bytes written, `-1` for null pointers, `-2` for invalid UTF-8, or `-3` if `out_cap` is too small.
///
/// # Safety
/// `in_ptr` must be readable for `in_len` bytes; `out_ptr` must be writable for `out_cap` bytes
/// and both allocations must remain live for the duration of the call. Runtime checks enforce
/// non-nullness, alignment, address bounds, and a 16 MiB cap; aliasing remains a caller contract.
#[no_mangle]
pub unsafe extern "C" fn horus_iptv_normalize_query(
    in_ptr: *const u8,
    in_len: usize,
    out_ptr: *mut u8,
    out_cap: usize,
) -> i32 {
    if !valid_ffi_bytes(in_ptr, in_len, MAX_FFI_INPUT_BYTES)
        || !valid_ffi_bytes(out_ptr, out_cap, MAX_FFI_INPUT_BYTES)
    {
        return -1;
    }
    let in_bytes = slice::from_raw_parts(in_ptr, in_len);
    let Ok(input) = core::str::from_utf8(in_bytes) else {
        return -2;
    };
    let normalized = normalize_search_text(input);
    let norm_bytes = normalized.as_bytes();
    if norm_bytes.len() > out_cap {
        return -3;
    }
    let out_slice = slice::from_raw_parts_mut(out_ptr, out_cap);
    out_slice[..norm_bytes.len()].copy_from_slice(norm_bytes);
    norm_bytes.len() as i32
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn ffi_rejects_null_zero_and_oversized_byte_ranges() {
        assert_eq!(
            unsafe { horus_iptv_is_safe_stream_url(core::ptr::null(), 0) },
            -1
        );
        assert_eq!(
            unsafe { horus_iptv_parse_m3u_count(core::ptr::null(), 0) },
            -1
        );
        assert_eq!(
            unsafe { horus_iptv_normalize_query(core::ptr::null(), 0, core::ptr::null_mut(), 0) },
            -1
        );

        let dangling = core::ptr::NonNull::<u8>::dangling().as_ptr();
        assert_eq!(
            unsafe { horus_iptv_is_safe_stream_url(dangling, MAX_URL_LEN + 1) },
            -1
        );
        assert_eq!(
            unsafe { horus_iptv_parse_m3u_count(dangling, MAX_FFI_INPUT_BYTES + 1) },
            -1
        );
        assert_eq!(
            unsafe { horus_iptv_parse_m3u_count(dangling, (isize::MAX as usize) + 1) },
            -1
        );
    }

    #[test]
    fn ffi_normalize_query_handles_zero_capacity_without_null_slices() {
        let input = b"abc";
        let mut output = [0_u8; 3];
        assert_eq!(
            unsafe {
                horus_iptv_normalize_query(input.as_ptr(), input.len(), output.as_mut_ptr(), 0)
            },
            -3
        );
        assert_eq!(
            unsafe { horus_iptv_normalize_query(input.as_ptr(), 0, output.as_mut_ptr(), 0) },
            0
        );
    }

    #[test]
    fn parses_m3u_deduplicates_and_rejects_malformed_or_unsafe_urls() {
        let playlist = "\u{FEFF}#EXTM3U\r\n\
            #EXTINF:-1 tvg-id=\"ar.news1\" tvg-name=\"Al Jazeera\" tvg-logo=\"https://img.example.com/aj.png\" group-title=\"أخبار, News\",الجزيرة مباشر\r\n\
            https://live.example.com/aj/index.m3u8\r\n\
            #EXTINF:-1 tvg-id=\"dup\" group-title=\"أخبار\",Duplicate Stream\r\n\
            https://live.example.com/aj/index.m3u8\r\n\
            #EXTINF:-1 tvg-id=\"bad1\" group-title=\"Bad\",Local File Injection\r\n\
            file:///etc/passwd\r\n\
            #EXTINF:-1 tvg-id=\"bad2\" group-title=\"Bad\",JS Injection\r\n\
            javascript:alert(1)\r\n\
            #EXTINF:-1 tvg-id=\"bad3\" group-title=\"Bad\",RTSP Disallowed\r\n\
            rtsp://legacy.example.com/stream\r\n\
            #EXTINF:-1 broken_attr_without_quote,Sports Channel HD\r\n\
            http://sports.example.com/ch1.ts\r\n\
            #EXTINF:-1 tvg-id=\"orphan\",Orphan Without URL\r\n";

        let channels = parse_m3u(playlist);
        assert_eq!(channels.len(), 2);

        assert_eq!(channels[0].tvg_id.as_deref(), Some("ar.news1"));
        assert_eq!(channels[0].tvg_name.as_deref(), Some("Al Jazeera"));
        assert_eq!(
            channels[0].tvg_logo.as_deref(),
            Some("https://img.example.com/aj.png")
        );
        assert_eq!(channels[0].group_title, "أخبار, News");
        assert_eq!(channels[0].title, "الجزيرة مباشر");
        assert_eq!(
            channels[0].stream_url,
            "https://live.example.com/aj/index.m3u8"
        );

        assert_eq!(channels[1].title, "Sports Channel HD");
        assert_eq!(channels[1].group_title, "Uncategorized");
        assert_eq!(channels[1].stream_url, "http://sports.example.com/ch1.ts");
    }

    #[test]
    fn unicode_arabic_and_english_search_normalizes_tashkeel_and_alef_variants() {
        let mut channels = parse_m3u(
            "#EXTM3U\n\
             #EXTINF:-1 tvg-id=\"eg1\" group-title=\"أفلام عربية\",أَخْبَارُ الإِسْكَنْدَرِيَّةِ\n\
             https://stream.example.com/alex.m3u8\n\
             #EXTINF:-1 tvg-id=\"sp1\" group-title=\"Sports\",beIN Sports HD\n\
             https://stream.example.com/bein.m3u8\n",
        );
        channels[1].is_favorite = true;

        // Search without hamza, without tashkeel, using ه instead of ة
        let found_ar = filter_channels(&channels, None, "اخبار الاسكندريه", false);
        assert_eq!(found_ar.len(), 1);
        assert_eq!(found_ar[0].tvg_id.as_deref(), Some("eg1"));

        // Case-insensitive English + favorites filter
        let found_en = filter_channels(&channels, Some("Sports"), "BEIN", true);
        assert_eq!(found_en.len(), 1);
        assert_eq!(found_en[0].tvg_id.as_deref(), Some("sp1"));

        // Non-favorite filtered out when favorites_only = true
        assert!(filter_channels(&channels, None, "اخبار", true).is_empty());
    }

    #[test]
    fn xmltv_epg_matches_current_and_next_programs_by_tvg_id() {
        let xml = r#"
            <?xml version="1.0" encoding="UTF-8"?>
            <tv>
              <programme start="20261208180000 +0200" stop="20261208190000 +0200" channel="ar.news1">
                <title lang="ar">النشرة الإخبارية &amp; التحليل</title>
              </programme>
              <programme start="20261208190000 +0200" stop="20261208200000 +0200" channel="ar.news1">
                <title lang="ar">وثائقي خاص</title>
              </programme>
              <programme start="20261208180000 +0200" stop="20261208193000 +0200" channel="sp1">
                <title lang="en">Live Match</title>
              </programme>
            </tv>
        "#;

        let programs = parse_xmltv_epg(xml);
        assert_eq!(programs.len(), 3);

        // 18:30 +0200 == 16:30 UTC
        let now = parse_xmltv_timestamp_utc("20261208183000 +0200").unwrap();
        let now_next = find_current_and_next_program(&programs, "ar.news1", now);
        assert_eq!(now_next.current.unwrap().title, "النشرة الإخبارية & التحليل");
        assert_eq!(now_next.next.unwrap().title, "وثائقي خاص");
    }

    #[test]
    fn reconnect_backoff_scales_exponentially_and_caps_cleanly() {
        let mut backoff = ReconnectBackoff::new(1_000, 10_000, 4);
        backoff.mark_connecting();
        assert_eq!(backoff.state(), StreamConnectionState::Connecting);
        assert_eq!(backoff.on_disconnect(), Some(1_000));
        assert_eq!(backoff.on_disconnect(), Some(2_000));
        assert_eq!(backoff.on_disconnect(), Some(4_000));
        assert_eq!(backoff.on_disconnect(), Some(8_000));
        assert_eq!(backoff.on_disconnect(), None);
        assert_eq!(backoff.state(), StreamConnectionState::Failed);

        backoff.mark_connected();
        assert_eq!(backoff.state(), StreamConnectionState::Playing);
        assert_eq!(backoff.on_disconnect(), Some(1_000));
    }

    #[test]
    fn c_ffi_exports_validate_urls_parse_counts_and_normalize_queries() {
        let good = b"https://cdn.example.com/live.m3u8";
        let bad = b"file:///C:/Windows/win.ini";
        let m3u = b"#EXTM3U\n#EXTINF:-1,One\nhttps://a.example.com/1.m3u8\n#EXTINF:-1,Two\nhttp://b.example.com/2.ts\n";
        let ar = "أَخْبَارٌ".as_bytes();
        let mut out_buf = [0u8; 64];

        unsafe {
            assert_eq!(horus_iptv_is_safe_stream_url(good.as_ptr(), good.len()), 1);
            assert_eq!(horus_iptv_is_safe_stream_url(bad.as_ptr(), bad.len()), 0);
            assert_eq!(horus_iptv_is_safe_stream_url(core::ptr::null(), 0), -1);
            assert_eq!(horus_iptv_parse_m3u_count(m3u.as_ptr(), m3u.len()), 2);
            assert_eq!(horus_iptv_next_backoff_ms(3, 1000, 15000), 4000);

            let written = horus_iptv_normalize_query(
                ar.as_ptr(),
                ar.len(),
                out_buf.as_mut_ptr(),
                out_buf.len(),
            );
            assert!(written > 0);
            let norm_str = core::str::from_utf8(&out_buf[..written as usize]).unwrap();
            assert_eq!(norm_str, "اخبار");
        }
    }
}
