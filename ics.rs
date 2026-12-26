//! Bounded iCalendar reader. Only VEVENT properties are forwarded to java.time.
use jni::{objects::{JByteArray, JObject}, sys::jstring, JNIEnv};
use serde_json::{Map, Value};

fn unescape(s: &str) -> Option<String> {
    let mut text = String::new();
    let mut chars = s.chars();
    while let Some(c) = chars.next() {
        text.push(if c == '\\' {
            match chars.next()? {
                'n' | 'N' => '\n',
                c @ (',' | ';' | '\\') => c,
                _ => return None,
            }
        } else { c });
    }
    Some(text)
}

fn parse(bytes: &[u8]) -> Option<String> {
    if bytes.len() > 4 * 1024 * 1024 || bytes.contains(&0) { return None; }
    let mut lines: Vec<Vec<u8>> = Vec::new();
    // Unfold bytes first, including folds inside a UTF-8 sequence.
    for part in bytes.split(|b| *b == b'\n') {
        let line = part.strip_suffix(b"\r").unwrap_or(part);
        if line.contains(&b'\r') { return None; }
        if matches!(line.first(), Some(b' ' | b'\t')) {
            lines.last_mut()?.extend_from_slice(&line[1..]);
        } else if !line.is_empty() { lines.push(line.to_vec()); }
        if lines.len() > 50000 || lines.last().is_some_and(|l| l.len() > 16384) { return None; }
    }
    let mut result = Vec::new();
    let mut stack: Vec<String> = Vec::new();
    let mut event = Map::new();
    let mut alerts = Vec::new();
    let mut trigger = None;
    let mut display = false;
    let mut closed = false;
    for bytes in &lines {
        if closed { return None; }
        let (name, val) = std::str::from_utf8(bytes).ok()?.split_once(':')?;
        let mut parts = name.split(';');
        let key = parts.next()?.to_ascii_uppercase();
        if key.is_empty() { return None; }
        let parent = stack.last().map(String::as_str).unwrap_or("");
        if key == "BEGIN" {
            let component = val.to_ascii_uppercase();
            match (parent, component.as_str()) {
                ("", "VCALENDAR") | ("VCALENDAR", "VEVENT" | "VTIMEZONE") |
                ("VTIMEZONE", "STANDARD" | "DAYLIGHT") | ("VEVENT", "VALARM") => (),
                _ => return None,
            }
            if component == "VALARM" {
                display = false;
                trigger = None;
            }
            stack.push(component);
        } else if key == "END" {
            if !stack.pop()?.eq_ignore_ascii_case(val) { return None; }
            closed = stack.is_empty();
            if val.eq_ignore_ascii_case("VALARM") && display {
                if alerts.len() >= 8 { return None; }
                alerts.push(trigger.take()?);
            }
            if val.eq_ignore_ascii_case("VEVENT") {
                event.insert("alarms".into(), Value::Array(std::mem::take(&mut alerts)));
                if result.len() >= 500 || !event.contains_key("DTSTART") { return None; }
                result.push(Value::Object(std::mem::take(&mut event)));
            }
        } else if parent.is_empty() { return None; }
        else if parent == "VALARM" {
            if key == "ACTION" { display = val.eq_ignore_ascii_case("DISPLAY"); }
            if key == "TRIGGER" {
                if trigger.is_some() || val.len() > 40 || parts.any(|p| !p.eq_ignore_ascii_case("RELATED=START")) { return None; }
                trigger = Some(Value::from(val));
            }
        }
        else if parent == "VEVENT" {
            let value = match key.as_str() {
                "SUMMARY" | "DESCRIPTION" | "LOCATION" | "UID" => unescape(val)?,
                "DTSTART" | "DTEND" | "EXDATE" => {
                    for param in parts {
                        let (param, v) = param.split_once('=')?;
                        let p = param.to_ascii_uppercase();
                        if !matches!(p.as_str(), "TZID" | "VALUE") || v.is_empty() ||
                            event.insert(format!("{key}_{p}"), Value::from(v.trim_matches('"'))).is_some() { return None; }
                    }
                    val.to_string()
                }
                "RRULE" if val.len() <= 512 => val.to_ascii_uppercase(),
                "RRULE" | "RDATE" | "EXRULE" | "RECURRENCE-ID" | "DURATION" => return None,
                _ => continue,
            };
            if event.insert(key, Value::from(value)).is_some() { return None; }
        }
    }
    if !closed || result.is_empty() { return None; }
    serde_json::to_string(&result).ok()
}

#[no_mangle]
pub extern "system" fn Java_org_smartiscan_calendar_IcsParser_decode(
    env: JNIEnv, _this: JObject, input: JByteArray,
) -> jstring {
    env.convert_byte_array(input).ok().and_then(|b| parse(&b))
        .and_then(|s| env.new_string(s).ok()).map_or(std::ptr::null_mut(), |s| s.into_raw())
}
