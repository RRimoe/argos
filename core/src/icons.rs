//! Icone dichiarate da un sito, dalla più adatta alla meno adatta.

use serde::Deserialize;
use url::Url;

#[derive(Deserialize)]
struct Manifest {
    #[serde(default)]
    icons: Vec<ManifestIcon>,
}

#[derive(Deserialize)]
struct ManifestIcon {
    src: String,
    #[serde(default)]
    sizes: String,
    #[serde(default)]
    purpose: String,
    #[serde(default, rename = "type")]
    kind: String,
}

/// Icone del manifest: prima quelle non ritagliabili, poi le più grandi.
pub fn from_manifest(json: &str, base: &Url) -> Vec<Url> {
    let Ok(manifest) = serde_json::from_str::<Manifest>(json) else { return Vec::new() };
    let mut icons: Vec<_> = manifest
        .icons
        .into_iter()
        .filter(|i| !i.kind.contains("svg") && !i.purpose.contains("monochrome"))
        .collect();
    icons.sort_by_key(|i| {
        let size = i
            .sizes
            .split_whitespace()
            .filter_map(|s| s.split(['x', 'X']).next()?.parse::<u32>().ok())
            .max()
            .unwrap_or(0);
        let only_maskable = i.purpose.contains("maskable") && !i.purpose.contains("any");
        (only_maskable, std::cmp::Reverse(size))
    });
    icons.iter().filter_map(|i| base.join(&i.src).ok()).collect()
}

#[derive(Debug, Default, PartialEq)]
pub struct PageLinks {
    pub manifest: Option<Url>,
    pub icons: Vec<Url>,
}

/// Legge i tag `<link>` di una pagina.
pub fn from_html(html: &str, base: &Url) -> PageLinks {
    let mut links = PageLinks::default();
    let mut touch = Vec::new();
    let mut plain = Vec::new();
    for part in html.split("<link").skip(1) {
        let tag = &part[..part.find('>').unwrap_or(part.len())];
        let (Some(rel), Some(href)) = (attribute(tag, "rel"), attribute(tag, "href")) else { continue };
        let Ok(url) = base.join(&href.replace("&amp;", "&")) else { continue };
        let rel = rel.to_ascii_lowercase();
        if rel == "manifest" {
            links.manifest.get_or_insert(url);
        } else if rel.contains("apple-touch-icon") {
            touch.push(url);
        } else if rel.split_whitespace().any(|r| r == "icon") {
            plain.push(url);
        }
    }
    links.icons = touch;
    links.icons.append(&mut plain);
    links
}

fn attribute<'a>(tag: &'a str, name: &str) -> Option<&'a str> {
    let mut rest = tag;
    loop {
        let at = rest.find(name)?;
        let starts_word = at == 0 || rest[..at].ends_with(|c: char| c.is_whitespace() || c == '"' || c == '\'');
        let after = rest[at + name.len()..].trim_start();
        rest = &rest[at + name.len()..];
        let Some(value) = after.strip_prefix('=').filter(|_| starts_word) else { continue };
        let value = value.trim_start();
        return match value.chars().next()? {
            q @ ('"' | '\'') => value[1..].split(q).next(),
            _ => value.split_whitespace().next(),
        };
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn best_manifest_icon_comes_first() {
        let base = Url::parse("https://a.example/app/manifest.webmanifest").unwrap();
        let json = r#"{"icons":[
            {"src":"/m.png","sizes":"512x512","purpose":"maskable"},
            {"src":"i/192.png","sizes":"192x192"},
            {"src":"i/512.png","sizes":"512x512","purpose":"any"},
            {"src":"/v.svg","type":"image/svg+xml"}]}"#;
        let got: Vec<_> = from_manifest(json, &base).iter().map(|u| u.path().to_string()).collect();
        assert_eq!(got, ["/app/i/512.png", "/app/i/192.png", "/m.png"]);
        assert!(from_manifest("<html>", &base).is_empty());
    }

    #[test]
    fn reads_link_tags() {
        let base = Url::parse("https://a.example/login").unwrap();
        let html = r#"<head><link rel="manifest" href="/m.json"/><link data-href="no" rel='icon' href='/f.ico?a=1&amp;b=2'>
            <link rel="apple-touch-icon" sizes="180x180" href="t.png"><link rel="stylesheet" href="s.css"></head>"#;
        let links = from_html(html, &base);
        assert_eq!(links.manifest.unwrap().path(), "/m.json");
        assert_eq!(links.icons.iter().map(|u| u.as_str()).collect::<Vec<_>>(),
            ["https://a.example/t.png", "https://a.example/f.ico?a=1&b=2"]);
        let bare = from_html("<link rel=manifest href=/x/m.json>", &base);
        assert_eq!(bare.manifest.unwrap().path(), "/x/m.json");
    }
}
