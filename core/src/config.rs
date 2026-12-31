//! File di configurazione: un JSON con l'elenco delle piattaforme.

use serde::{Deserialize, Serialize};
use url::Url;

/// Una piattaforma, cioè un'app installata da Argos.
#[derive(Debug, Clone, PartialEq, Eq, Serialize, Deserialize)]
pub struct Platform {
    /// Nome usato per cartelle, registro e finestre: solo `a-z`, `0-9` e `-`.
    pub id: String,
    pub name: String,
    pub url: Url,
    /// Altri domini della stessa piattaforma, oltre a quello di `url`.
    #[serde(default)]
    pub extra_hosts: Vec<String>,
    /// Quelli scritti con `http`: per gli altri vale solo `https`.
    #[serde(default)]
    pub http_origins: Vec<Url>,
}

/// Il file come lo scrive una persona.
#[derive(Deserialize)]
#[serde(deny_unknown_fields)]
struct File {
    piattaforme: Vec<Entry>,
}

#[derive(Deserialize)]
#[serde(deny_unknown_fields, rename_all = "camelCase")]
struct Entry {
    #[serde(default)]
    nome: String,
    #[serde(default)]
    url: String,
    #[serde(default)]
    altri_domini: Vec<String>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConfigError(String);

impl std::fmt::Display for ConfigError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.write_str(&self.0)
    }
}

impl std::error::Error for ConfigError {}

/// Un id valido: serve prima di usarlo in un percorso o in una chiave.
pub fn is_valid_id(id: &str) -> bool {
    !id.is_empty()
        && id.len() <= 40
        && id.bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b == b'-')
        && !id.starts_with('-')
        && !id.ends_with('-')
}

pub fn id_from_name(name: &str) -> String {
    let mut id = String::new();
    for c in name.chars() {
        let c = match c.to_lowercase().next().unwrap_or(c) {
            'à' | 'á' | 'â' | 'ä' => 'a',
            'è' | 'é' | 'ê' | 'ë' => 'e',
            'ì' | 'í' | 'î' | 'ï' => 'i',
            'ò' | 'ó' | 'ô' | 'ö' => 'o',
            'ù' | 'ú' | 'û' | 'ü' => 'u',
            c => c,
        };
        if c.is_ascii_alphanumeric() {
            id.push(c);
        } else if !id.is_empty() && !id.ends_with('-') {
            id.push('-');
        }
        if id.len() == 40 {
            break;
        }
    }
    id.trim_end_matches('-').to_string()
}

/// `https`, oppure `http` per le piattaforme interne che non hanno altro.
fn parse_address(text: &str) -> Result<Url, String> {
    let url = Url::parse(text).map_err(|_| format!("«{text}» non è un indirizzo valido"))?;
    let host = url.host_str().unwrap_or_default();
    if host.is_empty() {
        return Err(format!("«{text}» non è un indirizzo valido"));
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err("l'indirizzo non deve contenere nome utente o password".into());
    }
    match url.scheme() {
        "https" | "http" => Ok(url),
        _ => Err(format!("«{text}» deve iniziare con https:// o http://")),
    }
}

pub fn parse(text: &str) -> Result<Vec<Platform>, ConfigError> {
    let file: File = serde_json::from_str(text.trim_start_matches('\u{feff}')).map_err(|e| {
        ConfigError(if e.is_data() {
            format!("Riga {}: struttura non valida ({e})", e.line())
        } else {
            format!("Riga {}: il file non è un JSON valido, controlla virgole e virgolette", e.line())
        })
    })?;
    let mut out: Vec<Platform> = Vec::new();
    for (i, entry) in file.piattaforme.into_iter().enumerate() {
        let (name, address) = (entry.nome.trim(), entry.url.trim());
        // Voci lasciate in bianco nel modello.
        if name.is_empty() && address.is_empty() {
            continue;
        }
        let fail = |message: String| {
            ConfigError(match name {
                "" => format!("Piattaforma {}: {message}", i + 1),
                name => format!("{name}: {message}"),
            })
        };
        let id = id_from_name(name);
        if id.is_empty() {
            return Err(fail("manca il nome".into()));
        }
        // Il nome diventa quello di un collegamento di Windows.
        if name.chars().count() > 60 || name.contains(|c: char| c.is_control() || r#"\/:*?"<>|"#.contains(c)) {
            return Err(fail("il nome contiene caratteri non ammessi o è troppo lungo".into()));
        }
        if out.iter().any(|p| p.id == id) {
            return Err(fail("il nome compare due volte".into()));
        }
        if address.is_empty() {
            return Err(fail("manca l'indirizzo".into()));
        }
        let url = parse_address(address).map_err(fail)?;
        let mut extra_hosts = Vec::new();
        let mut http_origins = Vec::new();
        for extra in entry.altri_domini.iter().map(|d| d.trim()).filter(|d| !d.is_empty()) {
            let mut extra = parse_address(extra).map_err(fail)?;
            let host = extra.host_str().unwrap_or_default().to_string();
            if extra.scheme() == "http" {
                extra.set_path("");
                extra.set_query(None);
                extra.set_fragment(None);
                http_origins.push(extra);
            }
            if !extra_hosts.contains(&host) {
                extra_hosts.push(host);
            }
        }
        out.push(Platform { id, name: name.to_string(), url, extra_hosts, http_origins });
    }
    if out.is_empty() {
        return Err(ConfigError("Il file non contiene ancora nessuna piattaforma.".into()));
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn one(name: &str, url: &str) -> Result<Vec<Platform>, ConfigError> {
        parse(&serde_json::json!({ "piattaforme": [{ "nome": name, "url": url }] }).to_string())
    }

    #[test]
    fn reads_the_example() {
        let list = parse(include_str!("../../examples/esempio.json")).unwrap();
        assert_eq!(list.len(), 2);
        assert_eq!(list[0].id, "posta");
        assert_eq!(list[1].url.as_str(), "https://magazzino.example.com/app");
        assert_eq!(list[1].extra_hosts, ["documenti.example.net"]);
    }

    #[test]
    fn the_blank_template_is_valid_but_empty() {
        let e = parse(include_str!("../../examples/modello.json")).unwrap_err();
        assert_eq!(e.to_string(), "Il file non contiene ancora nessuna piattaforma.");
    }

    #[test]
    fn accepts_bom_crlf_and_blank_entries() {
        let text = "\u{feff}{\"piattaforme\":[\r\n{\"nome\":\"\",\"url\":\"\"},{\"nome\":\"Uno.due\",\"url\":\"https://a.example/?x=1\",\"altriDomini\":[\"\"]}]}";
        let list = parse(text).unwrap();
        assert_eq!(list.len(), 1);
        assert_eq!(list[0].id, "uno-due");
        assert_eq!(list[0].url.query(), Some("x=1"));
    }

    #[test]
    fn rejects_unsafe_entries() {
        for (name, url) in [
            ("A", "ftp://a.example"),
            ("A", "file:///c:/x"),
            ("A", "javascript:alert(1)"),
            ("A", "https://u:p@a.example"),
            ("A", "a.example"),
            ("A", ""),
            ("", "https://a.example"),
            ("..\\x", "https://a.example"),
        ] {
            assert!(one(name, url).is_err(), "{name} {url}");
        }
        assert!(one("Prova", "http://server:8080/app").is_ok());
    }

    #[test]
    fn errors_say_where() {
        let message = |t: &str| parse(t).unwrap_err().to_string();
        assert!(message("{\n\"piattaforme\": [\n{\"nome\": \"A\" \"url\": \"\"}]}").starts_with("Riga 3: il file non è un JSON"));
        assert!(message("{\"piattaforme\":[{\"name\":\"A\"}]}").contains("struttura non valida"));
        let twice = "{\"piattaforme\":[{\"nome\":\"A\",\"url\":\"https://a.example\"},{\"nome\":\"a\",\"url\":\"https://b.example\"}]}";
        assert_eq!(message(twice), "a: il nome compare due volte");
    }

    #[test]
    fn ids_are_safe_in_paths() {
        assert!(is_valid_id(&id_from_name("  Città & Co. ")));
        assert_eq!(id_from_name("Città & Co."), "citta-co");
        for bad in ["", "..", "a/b", "A", "-a", "a\\b"] {
            assert!(!is_valid_id(bad), "{bad}");
        }
    }
}
