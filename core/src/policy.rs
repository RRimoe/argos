//! Cosa può fare una pagina: quali indirizzi restano in Argos, quali passano
//! al browser di sistema, quali si fermano.

use crate::config::Platform;
use url::Url;

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Destination {
    /// Pagina della piattaforma: resta in Argos.
    Inside,
    /// Sito esterno, e-mail o telefono: ci pensa il sistema.
    System,
    Blocked,
}

impl Platform {
    /// Il dominio della piattaforma, i suoi sottodomini e quelli aggiunti.
    /// `http` vale solo se la piattaforma stessa è in `http` (sviluppo).
    pub fn owns(&self, url: &Url) -> bool {
        let Some(host) = url.host_str() else { return false };
        if url.scheme() != "https" && url.scheme() != self.url.scheme() {
            return false;
        }
        self.url
            .host_str()
            .into_iter()
            .chain(self.extra_hosts.iter().map(String::as_str))
            .any(|own| {
                host == own
                    || (own.parse::<std::net::IpAddr>().is_err()
                        && host.strip_suffix(own).is_some_and(|rest| rest.ends_with('.')))
            })
    }

    /// Le stesse origini di [`owns`](Self::owns), come le scrive Android WebView.
    pub fn origin_rules(&self) -> Vec<String> {
        let port = self.url.port().map(|p| format!(":{p}")).unwrap_or_default();
        let mut rules = Vec::new();
        for (own, port) in self
            .url
            .host_str()
            .into_iter()
            .map(|h| (h, port.as_str()))
            .chain(self.extra_hosts.iter().map(|h| (h.as_str(), "")))
        {
            let scheme = if port.is_empty() { "https" } else { self.url.scheme() };
            rules.push(format!("{scheme}://{own}{port}"));
            if own.parse::<std::net::IpAddr>().is_err() {
                rules.push(format!("{scheme}://*.{own}{port}"));
            }
        }
        rules
    }

    pub fn destination(&self, url: &Url) -> Destination {
        match url.scheme() {
            "http" | "https" if self.owns(url) => Destination::Inside,
            "http" | "https" | "mailto" | "tel" => Destination::System,
            // Una finestra che la pagina riempie da sola (stampa, presentazione).
            "about" if matches!(url.path(), "blank" | "srcdoc") => Destination::Inside,
            // File generati dalla pagina: `blob:https://dominio/…`.
            "blob" => match Url::parse(url.path()) {
                Ok(inner) if self.owns(&inner) => Destination::Inside,
                _ => Destination::Blocked,
            },
            _ => Destination::Blocked,
        }
    }
}

/// Google rifiuta l'accesso dalle finestre incorporate nelle app.
pub fn is_google_sign_in(url: &Url) -> bool {
    url.host_str() == Some("accounts.google.com")
}

#[cfg(test)]
mod tests {
    use super::*;
    use Destination::*;

    fn check(url: &str, extra: &[&str], cases: &[(&str, Destination)]) {
        let config = serde_json::json!({ "piattaforme": [{ "nome": "P", "url": url, "altriDomini": extra }] });
        let p = crate::config::parse(&config.to_string()).unwrap().remove(0);
        for (url, want) in cases {
            assert_eq!(p.destination(&Url::parse(url).unwrap()), *want, "{url}");
        }
    }

    #[test]
    fn only_own_domains_stay_inside() {
        check(
            "https://app.example.com",
            &["https://files.example.net"],
            &[
                ("https://app.example.com/x", Inside),
                ("https://sim.app.example.com/", Inside),
                ("https://files.example.net/a", Inside),
                ("https://example.com/", System),
                ("https://evilapp.example.com/", System),
                ("https://app.example.com.evil.test/", System),
                ("https://app.example.com@evil.test/", System),
                ("http://app.example.com/", System),
                ("mailto:a@example.com", System),
                ("about:blank", Inside),
                ("blob:https://app.example.com/1", Inside),
                ("blob:https://evil.test/1", Blocked),
                ("file:///C:/Windows", Blocked),
                ("javascript:alert(1)", Blocked),
                ("data:text/html,x", Blocked),
                ("ms-settings:privacy", Blocked),
            ],
        );
    }

    #[test]
    fn rules_for_android() {
        let config = r#"{"piattaforme":[{"nome":"P","url":"https://a.example/x","altriDomini":["https://b.example"]},
            {"nome":"L","url":"http://127.0.0.1:4599"}]}"#;
        let list = crate::config::parse(config).unwrap();
        assert_eq!(
            list[0].origin_rules(),
            ["https://a.example", "https://*.a.example", "https://b.example", "https://*.b.example"]
        );
        assert_eq!(list[1].origin_rules(), ["http://127.0.0.1:4599"]);
    }

    #[test]
    fn local_development() {
        check(
            "http://localhost:3000",
            &[],
            &[("http://localhost:3000/a", Inside), ("http://127.0.0.1/", System)],
        );
    }
}
