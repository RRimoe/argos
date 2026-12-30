//! Icona dell'app, presa dal sito.

use super::Result;
use argos_core::{config::Platform, icons};
use image::{codecs::ico::{IcoEncoder, IcoFrame}, imageops::FilterType, DynamicImage, ExtendedColorType};
use std::{path::Path, time::Duration};
use ureq::tls::{TlsConfig, TlsProvider};
use url::Url;

const FALLBACK: &[u8] = include_bytes!("../../icons/icon.png");

pub fn agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        // I certificati sono quelli di Windows, compresi quelli aziendali.
        .tls_config(TlsConfig::builder().provider(TlsProvider::NativeTls).build())
        .timeout_global(Some(Duration::from_secs(10)))
        .build()
        .into()
}

/// Scarica al massimo 4 MB e restituisce anche l'indirizzo finale.
fn get(agent: &ureq::Agent, url: &Url) -> Result<(Vec<u8>, Url)> {
    use ureq::ResponseExt;
    let mut res = agent.get(url.as_str()).call()?;
    let end = Url::parse(&res.get_uri().to_string())?;
    let body = res.body_mut().with_config().limit(4 * 1024 * 1024).read_to_vec()?;
    Ok((body, end))
}

fn find(p: &Platform) -> Option<DynamicImage> {
    let agent = agent();
    let mut candidates = Vec::new();
    if let Ok((html, base)) = get(&agent, &p.url) {
        let links = icons::from_html(&String::from_utf8_lossy(&html), &base);
        if let Some((json, base)) = links.manifest.and_then(|m| get(&agent, &m).ok()) {
            candidates = icons::from_manifest(&String::from_utf8_lossy(&json), &base);
        }
        candidates.extend(links.icons);
    }
    candidates.extend(p.url.join("/favicon.ico").ok());
    candidates
        .iter()
        .filter(|u| matches!(u.scheme(), "https" | "http"))
        .take(8)
        .find_map(|u| image::load_from_memory(&get(&agent, u).ok()?.0).ok())
}

/// Scrive `icon.ico` e `icon.png` nella cartella dell'app.
pub fn write(p: &Platform, dir: &Path) -> Result<()> {
    let image = match find(p) {
        Some(image) => image,
        None => image::load_from_memory(FALLBACK)?,
    };
    let sized = |px: u32| image.resize_exact(px, px, FilterType::Lanczos3).into_rgba8();
    let frames = [16, 24, 32, 48, 64, 256]
        .into_iter()
        .map(|px| IcoFrame::as_png(&sized(px), px, px, ExtendedColorType::Rgba8))
        .collect::<std::result::Result<Vec<_>, _>>()?;
    IcoEncoder::new(std::fs::File::create(dir.join("icon.ico"))?).encode_images(&frames)?;
    sized(128).save(dir.join("icon.png"))?;
    Ok(())
}
