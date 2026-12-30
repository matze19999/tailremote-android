use std::net::Ipv4Addr;
use std::sync::LazyLock;

use jni::JNIEnv;
use jni::objects::{JByteArray, JClass, JString};
use jni::sys::{jbyteArray, jint, jstring};
use percent_encoding::percent_decode_str;
use regex_lite::{Captures, Regex};
use serde::{Deserialize, Serialize};
use serde_json::{Value, json};
use url::{Host, Url};

const MAX_URL: usize = 4096;
const MAX_HOSTS: usize = 100;
const MAX_SCROLL_SCRIPT: i32 = 1024 * 1024;
const TOUCH_SCROLL_GAIN: u8 = 3;

// Match the two touch-wheel emitters in both source modules and minified viewer bundles.
// Desktop wheel events and the floating mouse wheel do not emit negative identifier pairs.
static TOUCH_WHEEL: LazyLock<Regex> = LazyLock::new(|| {
    Regex::new(
        r#"(?x)
        (?P<start> \btype\s*:\s*["']wheel["']\s*,\s*
            (?: (?P<drag>\.\.\.\s*[$a-zA-Z_][$a-zA-Z_0-9]*\s*\.\s*pos)
                | x\s*:\s*[$a-zA-Z_][$a-zA-Z_0-9]*\s*,\s*y\s*:\s*[$a-zA-Z_][$a-zA-Z_0-9]*)
            \s*,\s*dx\s*:\s*)
        (?P<dx>-\s*[$a-zA-Z_][$a-zA-Z_0-9]*)
        (?P<separator>\s*,\s*dy\s*:\s*)
        (?P<dy>-\s*[$a-zA-Z_][$a-zA-Z_0-9]*)
        (?P<end>\s*,\s*modifiers\s*:)"#,
    )
    .expect("Touch-wheel emitter expression is valid")
});

fn faster_touch_scroll(source: &str) -> Option<String> {
    if !source.contains("pinchStartSpan") || !source.contains("zoomArm") {
        return None;
    }
    let mut matches = TOUCH_WHEEL.captures_iter(source);
    let first = matches.next()?;
    let second = matches.next()?;
    if first.name("drag").is_some() == second.name("drag").is_some() || matches.next().is_some() {
        return None;
    }
    Some(
        TOUCH_WHEEL
            .replace_all(source, |m: &Captures<'_>| {
                format!(
                    "{}({})*{TOUCH_SCROLL_GAIN}{}({})*{TOUCH_SCROLL_GAIN}{}",
                    &m["start"], &m["dx"], &m["separator"], &m["dy"], &m["end"]
                )
            })
            .into_owned(),
    )
}

#[derive(Debug, Serialize)]
struct Endpoint {
    url: String,
    origin: String,
    address: String,
    label: String,
    direct: bool,
    has_token: bool,
}

fn private_ipv4(ip: Ipv4Addr) -> bool {
    let [first, second, ..] = ip.octets();
    ip.is_private() || (first == 100 && (64..=127).contains(&second))
}

fn strict_url(input: &str) -> Option<Url> {
    if input.len() > MAX_URL
        || input.contains(['\\', '@'])
        || input.chars().any(char::is_whitespace)
    {
        return None;
    }
    let (_, after_scheme) = input.split_once("://")?;
    let authority = after_scheme.split(['/', '?', '#']).next()?;
    if authority.is_empty() || authority.contains('%') {
        return None;
    }
    let url = Url::parse(input).ok()?;
    (matches!(url.scheme(), "https" | "http")
        && url.has_host()
        && url.username().is_empty()
        && url.password().is_none()
        && url.port() != Some(0))
    .then_some(url)
}

fn token(value: &str) -> bool {
    (1..=256).contains(&value.len())
        && value
            .bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_'))
}

fn display_path(path: &str) -> bool {
    path.strip_prefix("/display/")
        .is_some_and(|id| !id.is_empty() && !id.contains('/') && id.len() <= 512)
}

fn endpoint(input: &str) -> Result<Endpoint, &'static str> {
    let input = input.trim();
    let expanded;
    let candidate = if input.contains("://") {
        input
    } else {
        expanded = format!("https://{input}");
        &expanded
    };
    let mut url = strict_url(candidate).ok_or("address")?;
    if url.fragment().is_some() {
        return Err("address");
    }
    let direct = url.scheme() == "http";
    if direct {
        let literal = candidate
            .split_once("://")
            .map(|(_, rest)| rest)
            .and_then(|rest| rest.split(['/', '?', '#', ':']).next());
        match url.host() {
            Some(Host::Ipv4(ip))
                if private_ipv4(ip) && literal == Some(ip.to_string().as_str()) => {}
            Some(Host::Ipv6(ip)) if ip.segments()[0] & 0xfe00 == 0xfc00 => {}
            _ => return Err("private"),
        }
    }
    // MagicDNS URLs entered without a port use TailRemote's default HTTPS port.
    let authority = candidate
        .split_once("://")
        .unwrap()
        .1
        .split(['/', '?', '#'])
        .next()
        .unwrap();
    if !input.contains("://")
        && !authority.contains(':')
        && url.host_str().is_some_and(|host| host.ends_with(".ts.net"))
    {
        url.set_port(Some(7443)).map_err(|_| "address")?;
    }
    let short_token = url
        .path()
        .strip_prefix("/T/")
        .or_else(|| url.path().strip_prefix("/t/"));
    if let Some(value) = short_token {
        if !token(value) || url.query().is_some() {
            return Err("link");
        }
    } else if url.path() != "/" && !display_path(url.path()) {
        return Err("link");
    }
    let mut has_token = short_token.is_some();
    let mut has_codec = false;
    for (key, value) in url.query_pairs() {
        match key.as_ref() {
            "token" if !has_token && token(&value) => has_token = true,
            "codec"
                if !has_codec && matches!(value.as_ref(), "h264" | "hevc" | "h265" | "auto") =>
            {
                has_codec = true
            }
            _ => return Err("link"),
        }
    }
    let origin = url.origin().ascii_serialization();
    let address = origin.split_once("://").unwrap().1.to_owned();
    let label = match url.host() {
        Some(Host::Domain(domain)) => domain.split('.').next().unwrap_or(domain).to_owned(),
        _ => url.host_str().unwrap_or_default().to_owned(),
    }
    .chars()
    .take(60)
    .collect();
    Ok(Endpoint {
        url: url.into(),
        origin,
        address,
        label,
        direct,
        has_token,
    })
}

fn allowed(origin: &str, target: &str, mode: &str) -> bool {
    let Some(url) = strict_url(target) else {
        return false;
    };
    if url.origin().ascii_serialization() != origin {
        return false;
    }
    match mode {
        "resource" => true,
        "page" => url.path() == "/" || display_path(url.path()),
        "download" => {
            let mut query = url.query_pairs();
            url.path() == "/api/files/download"
                && url.fragment().is_none()
                && query
                    .next()
                    .is_some_and(|(key, value)| key == "token" && token(&value))
                && query.next().is_none()
        }
        _ => false,
    }
}

#[derive(Clone, Debug, Deserialize, Serialize)]
struct Device {
    origin: String,
    name: String,
    favorite: bool,
    last_used: u64,
}

fn name(input: &str) -> Option<String> {
    let input = input.trim();
    (!input.is_empty()
        && input.chars().count() <= 60
        && !input.chars().any(|c| {
            c.is_control() || matches!(c, '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
        }))
    .then(|| input.to_owned())
}

fn device_origin(input: &str) -> Option<String> {
    let parsed = endpoint(input).ok()?;
    (parsed.origin == input).then_some(parsed.origin)
}

fn devices(payload: &Value) -> Result<Value, &'static str> {
    let mut list: Vec<Device> =
        serde_json::from_value(payload["devices"].clone()).unwrap_or_default();
    list.truncate(MAX_HOSTS);
    list.retain(|d| device_origin(&d.origin).is_some() && name(&d.name).is_some());
    let origin = field(payload, "origin");
    let item = list.iter().position(|d| d.origin == origin);
    match field(payload, "action") {
        "list" => {}
        "remove" => list.retain(|d| d.origin != origin),
        "favorite" => {
            let d = list.get_mut(item.ok_or("device")?).ok_or("device")?;
            d.favorite = !d.favorite;
        }
        "rename" => {
            let d = list.get_mut(item.ok_or("device")?).ok_or("device")?;
            d.name = name(field(payload, "name")).ok_or("name")?;
        }
        "remember" => {
            let origin = device_origin(origin).ok_or("address")?;
            let last_used = payload["now"].as_u64().unwrap_or_default();
            if let Some(index) = item {
                list[index].last_used = last_used;
            } else {
                if list.len() >= MAX_HOSTS {
                    return Err("limit");
                }
                let name = name(field(payload, "name")).ok_or("name")?;
                list.push(Device {
                    origin,
                    name,
                    favorite: false,
                    last_used,
                });
            }
        }
        _ => return Err("command"),
    }
    list.sort_by(|a, b| {
        b.favorite
            .cmp(&a.favorite)
            .then_with(|| b.last_used.cmp(&a.last_used))
            .then_with(|| a.name.to_lowercase().cmp(&b.name.to_lowercase()))
            .then_with(|| a.origin.cmp(&b.origin))
    });
    Ok(json!(list))
}

fn field<'a>(payload: &'a Value, key: &str) -> &'a str {
    payload[key].as_str().unwrap_or_default()
}

fn download_name(disposition: &str, fallback: &str) -> String {
    let encoded = disposition.rsplit(';').find_map(|parameter| {
        let (key, value) = parameter.trim().split_once('=')?;
        if !key.eq_ignore_ascii_case("filename*") {
            return None;
        }
        let (charset, rest) = value.trim().split_once('\'')?;
        let (_, value) = rest.split_once('\'')?;
        if !charset.eq_ignore_ascii_case("UTF-8") {
            return None;
        }
        percent_decode_str(value)
            .decode_utf8()
            .ok()
            .map(|name| name.into_owned())
    });
    let name: String = encoded
        .as_deref()
        .unwrap_or(fallback)
        .chars()
        .take(160)
        .map(|c| {
            if c.is_control()
                || matches!(c, '/' | '\\' | '\u{202a}'..='\u{202e}' | '\u{2066}'..='\u{2069}')
            {
                '_'
            } else {
                c
            }
        })
        .collect();
    match name.trim() {
        "" | "." | ".." => "download.bin".to_owned(),
        clean => clean.to_owned(),
    }
}

fn command(payload: &Value) -> Result<Value, &'static str> {
    match field(payload, "op") {
        "endpoint" => Ok(json!(endpoint(field(payload, "input"))?)),
        "devices" => devices(payload),
        "download_name" => Ok(json!(download_name(
            field(payload, "disposition"),
            field(payload, "fallback")
        ))),
        _ => Err("command"),
    }
}

fn qr(data: &[u8], width: usize, height: usize) -> Option<Endpoint> {
    let pixels = width.checked_mul(height)?;
    if width < 21 || height < 21 || pixels > 1_500_000 || data.len() < pixels {
        return None;
    }
    let mut image =
        rqrr::PreparedImage::prepare_from_greyscale(width, height, |x, y| data[y * width + x]);
    image.detect_grids().into_iter().find_map(|grid| {
        let (_, text) = grid.decode().ok()?;
        if !text.contains("://") {
            return None;
        }
        endpoint(&text).ok()
    })
}

fn response(env: &mut JNIEnv, value: Result<Value, &'static str>) -> jstring {
    let json = match value {
        Ok(value) => json!({"value": value}),
        Err(code) => json!({"error": code}),
    };
    env.new_string(json.to_string())
        .map_or(std::ptr::null_mut(), JString::into_raw)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_tailremote_android_Core_command(
    mut env: JNIEnv,
    _: JClass,
    input: JString,
) -> jstring {
    let result = env
        .get_string(&input)
        .map_err(|_| "command")
        .and_then(|input| {
            let input: String = input.into();
            if input.len() > 200_000 {
                return Err("command");
            }
            command(&serde_json::from_str(&input).map_err(|_| "command")?)
        });
    response(&mut env, result)
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_tailremote_android_Core_allows(
    mut env: JNIEnv,
    _: JClass,
    origin: JString,
    target: JString,
    mode: JString,
) -> u8 {
    let get = |env: &mut JNIEnv, input: &JString| -> Option<String> {
        env.get_string(input).ok().map(Into::into)
    };
    let result = (|| {
        Some(allowed(
            &get(&mut env, &origin)?,
            &get(&mut env, &target)?,
            &get(&mut env, &mode)?,
        ))
    })();
    u8::from(result.unwrap_or(false))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_tailremote_android_Core_decodeQr(
    mut env: JNIEnv,
    _: JClass,
    bytes: JByteArray,
    width: jint,
    height: jint,
) -> jstring {
    let result = env
        .get_array_length(&bytes)
        .ok()
        .filter(|len| *len <= 2_500_000)
        .and_then(|_| env.convert_byte_array(bytes).ok())
        .and_then(|data| qr(&data, width as usize, height as usize));
    response(&mut env, result.map(|value| json!(value)).ok_or("qr"))
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_org_tailremote_android_Core_fasterTouchScroll(
    env: JNIEnv,
    _: JClass,
    bytes: JByteArray,
) -> jbyteArray {
    env.get_array_length(&bytes)
        .ok()
        .filter(|len| *len <= MAX_SCROLL_SCRIPT)
        .and_then(|_| env.convert_byte_array(bytes).ok())
        .and_then(|bytes| faster_touch_scroll(std::str::from_utf8(&bytes).ok()?))
        .and_then(|source| env.byte_array_from_slice(source.as_bytes()).ok())
        .map_or(std::ptr::null_mut(), JByteArray::into_raw)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn accelerates_only_two_finger_drag_and_momentum() {
        let bundled = concat!(
            r#"g.pinchStartSpan=1;g.zoomArm=!1;a({type:"wheel",x:te,y:ne,dx:-r,dy:-s,modifiers:l()});"#,
            r#"a({type:"wheel",...r.pos,dx:-$a,dy:-c,modifiers:l()});"#,
            r#"a({type:"wheel",...n,dx:t.deltaX*i,dy:t.deltaY*i,modifiers:Z(t)});"#,
            r#"a({type:"wheel",...R.pos,dx:e,dy:n,modifiers:Z()});"#,
        );
        let patched = faster_touch_scroll(bundled).unwrap();
        assert!(patched.contains("dx:(-r)*3,dy:(-s)*3"));
        assert!(patched.contains("dx:(-$a)*3,dy:(-c)*3"));
        assert!(patched.contains("dx:t.deltaX*i,dy:t.deltaY*i"));
        assert!(patched.contains("dx:e,dy:n"));
        assert!(faster_touch_scroll(&patched).is_none());

        let modules = "g.pinchStartSpan = 1; g.zoomArm = false;\n\
            send({ type: 'wheel', x: inertiaScrollX, y: inertiaScrollY, dx: -stepX, dy: -stepY, modifiers: modifiers() });\n\
            send({ type: 'wheel', ...state.pos, dx: -dx, dy: -dy, modifiers: modifiers() });";
        let patched = faster_touch_scroll(modules).unwrap();
        assert!(patched.contains("dx: (-stepX)*3, dy: (-stepY)*3"));
        assert!(patched.contains("dx: (-dx)*3, dy: (-dy)*3"));
        assert!(faster_touch_scroll("g.pinchStartSpan=1;g.zoomArm=true;").is_none());
        assert!(faster_touch_scroll(&format!("{modules}\n{modules}")).is_none());
    }

    #[test]
    fn normalizes_magic_dns_and_preserves_explicit_port() {
        assert_eq!(
            endpoint(" Home.TAIL.ts.net ").unwrap().url,
            "https://home.tail.ts.net:7443/"
        );
        assert_eq!(
            endpoint("https://home.tail.ts.net:443/").unwrap().origin,
            "https://home.tail.ts.net"
        );
        assert_eq!(
            endpoint("https://[fd00::1]:7443/").unwrap().address,
            "[fd00::1]:7443"
        );
    }

    #[test]
    fn accepts_upstream_qr_formats_without_exposing_token_in_origin() {
        for suffix in [
            "/T/q1a-JgX_",
            "/t/q1a-JgX_",
            "/?token=q1a-JgX_",
            "/display/27?token=q1a-JgX_&codec=h264",
        ] {
            let ep = endpoint(&format!("http://192.168.1.30:7444{suffix}")).unwrap();
            assert!(ep.has_token && ep.direct);
            assert_eq!(ep.origin, "http://192.168.1.30:7444");
        }
    }

    #[test]
    fn rejects_public_http_non_literals_and_ambiguous_urls() {
        for input in [
            "http://8.8.8.8",
            "http://100.128.0.1",
            "http://desktop.local",
            "http://192.168.0256",
            "http://0xc0a80101",
            "http://127.0.0.1",
            "http://[::ffff:192.168.1.1]",
            "file:///x",
            "https:////evil.test",
            "https://@evil.test",
            "https://a.test\\@evil.test",
            "https://%61.test",
            "https://a.test/?token=one&token=two",
            "https://a.test/#token=one",
            "https://a.test/elsewhere",
            "https://a.test:0",
        ] {
            assert!(endpoint(input).is_err(), "{input}");
        }
        assert!(endpoint("http://100.64.0.1:7444").is_ok());
        assert!(endpoint("http://[fd12::47]:7444").is_ok());
    }

    #[test]
    fn origin_and_download_boundaries() {
        let origin = "https://home.tail.ts.net:7443";
        assert!(allowed(origin, &format!("{origin}/display/7"), "page"));
        assert!(allowed(
            origin,
            &format!("{origin}/api/files/download?token=good-value"),
            "download"
        ));
        assert!(!allowed(
            origin,
            &format!("{origin}/api/files/download?token=good&other=x"),
            "download"
        ));
        assert!(!allowed(origin, &format!("{origin}/api/status"), "page"));
        assert!(!allowed(
            origin,
            "https://home.tail.ts.net/display/7",
            "page"
        ));
        assert!(!allowed(
            origin,
            "http://home.tail.ts.net:7443/display/7",
            "page"
        ));
        assert!(!allowed(origin, "https://outside.test/", "resource"));
    }

    #[test]
    fn manages_favorites_recency_and_removal() {
        let origin = "https://alpha.ts.net:7443";
        let a = devices(
            &json!({"action":"remember", "devices":[],"origin":origin,"name":"Alpha","now":1}),
        )
        .unwrap();
        let b = devices(&json!({"action":"remember", "devices":a,"origin":"https://beta.ts.net:7443","name":"Beta","now":2})).unwrap();
        assert_eq!(b[0]["name"], "Beta");
        let a = devices(&json!({"action":"favorite", "devices":b,"origin":origin})).unwrap();
        assert_eq!(a[0]["name"], "Alpha");
        let a = devices(&json!({"action":"rename", "devices":a,"origin":origin,"name":"Büro"}))
            .unwrap();
        assert_eq!(a[0]["name"], "Büro");
        let b = devices(&json!({"action":"remove", "devices":a,"origin":origin})).unwrap();
        assert_eq!(b.as_array().unwrap().len(), 1);
    }

    #[test]
    fn qr_rejects_bad_dimensions_and_blank_images() {
        assert!(qr(&[], usize::MAX, 2).is_none());
        assert!(qr(&[255; 2500], 50, 50).is_none());
    }

    #[test]
    fn download_preserves_unicode_and_sanitizes_paths() {
        assert_eq!(
            download_name(
                "attachment; filename=ascii.png; filename*=UTF-8''%E6%96%87%E4%BB%B6%20caf%C3%A9.png",
                "file.bin"
            ),
            "文件 café.png"
        );
        assert_eq!(
            download_name("attachment; filename*=UTF-8''a%2Fb%00.txt", "file.bin"),
            "a_b_.txt"
        );
        assert_eq!(download_name("attachment", ".."), "download.bin");
    }
}
