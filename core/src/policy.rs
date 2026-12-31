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
    /// Il dominio della piattaforma e quelli aggiunti. Vero se nel file di
    /// configurazione è scritto con `http`.
    fn hosts(&self) -> impl Iterator<Item = (&str, bool)> {
        let extra = self.extra_hosts.iter().map(|host| {
            (host.as_str(), self.http_origins.iter().any(|o| o.host_str() == Some(host)))
        });
        self.url.host_str().map(|host| (host, self.url.scheme() == "http")).into_iter().chain(extra)
    }

    /// Il dominio della piattaforma, i suoi sottodomini e quelli aggiunti.
    /// `http` vale solo dove lo dice il file di configurazione: una piattaforma
    /// in `https` non può scendere a `http`.
    pub fn owns(&self, url: &Url) -> bool {
        let Some(host) = url.host_str() else { return false };
        self.hosts().any(|(own, http)| {
            (url.scheme() == "https" || http && url.scheme() == "http")
                && (host == own || !is_ip(own) && host.strip_suffix(own).is_some_and(|rest| rest.ends_with('.')))
        })
    }

    /// Le stesse origini di [`owns`](Self::owns), come le scrive Android WebView.
    pub fn origin_rules(&self) -> Vec<String> {
        let mut rules = Vec::new();
        let mut add = |scheme: &str, host: &str, port: Option<u16>| {
            let port = port.map(|p| format!(":{p}")).unwrap_or_default();
            rules.push(format!("{scheme}://{host}{port}"));
            if !is_ip(host) {
                rules.push(format!("{scheme}://*.{host}{port}"));
            }
        };
        for url in std::iter::once(&self.url).chain(&self.http_origins) {
            add(url.scheme(), url.host_str().unwrap_or_default(), url.port());
        }
        for (host, _) in self.hosts() {
            add("https", host, None);
        }
        rules.sort();
        rules.dedup();
        rules
    }

    /// Gli indirizzi `http` scelti da chi ha scritto il file. Il motore del
    /// browser lì spegne il salvataggio dei file e altre funzioni: Argos su
    /// Windows gli dice di trattarli come sicuri.
    pub fn http_origins(&self) -> Vec<String> {
        std::iter::once(&self.url)
            .chain(&self.http_origins)
            .filter(|url| url.scheme() == "http")
            .map(|url| url.origin().ascii_serialization())
            // Finiscono nella riga di comando di WebView2.
            .filter(|o| o.bytes().all(|b| b.is_ascii_alphanumeric() || b"-._:/[]".contains(&b)))
            .collect()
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

fn is_ip(host: &str) -> bool {
    host.starts_with('[') || host.parse::<std::net::IpAddr>().is_ok()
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
            ["https://*.a.example", "https://*.b.example", "https://a.example", "https://b.example"]
        );
        assert_eq!(list[1].origin_rules(), ["http://127.0.0.1:4599", "https://127.0.0.1"]);
    }

    #[test]
    fn http_only_where_the_file_says_so() {
        check(
            "http://server:8080/app",
            &["https://a.example", "http://10.0.0.5:81/x?y"],
            &[
                ("http://server:8080/a", Inside),
                ("https://server/a", Inside),
                ("http://10.0.0.5:81/", Inside),
                ("https://a.example/", Inside),
                ("http://a.example/", System),
                ("http://altro/", System),
            ],
        );
        let config = r#"{"piattaforme":[{"nome":"P","url":"http://server:8080/app","altriDomini":["https://a.example","http://10.0.0.5:81/x?y"]}]}"#;
        let p = crate::config::parse(config).unwrap().remove(0);
        assert_eq!(p.http_origins(), ["http://server:8080", "http://10.0.0.5:81"]);
        assert!(p.origin_rules().contains(&"http://10.0.0.5:81".to_string()));
        assert!(!p.origin_rules().contains(&"http://a.example".to_string()));
    }
}
