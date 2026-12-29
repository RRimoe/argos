//! File di configurazione: una riga per piattaforma, `Nome = indirizzo`.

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
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ConfigError {
    pub line: usize,
    pub message: String,
}

impl std::fmt::Display for ConfigError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        if self.line == 0 {
            f.write_str(&self.message)
        } else {
            write!(f, "Riga {}: {}", self.line, self.message)
        }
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

/// `https` ovunque; `http` solo verso il computer stesso, per lo sviluppo.
fn parse_address(text: &str) -> Result<Url, String> {
    let url = Url::parse(text).map_err(|_| format!("«{text}» non è un indirizzo valido"))?;
    let host = url.host_str().unwrap_or_default();
    if host.is_empty() {
        return Err(format!("«{text}» non è un indirizzo valido"));
    }
    if !url.username().is_empty() || url.password().is_some() {
        return Err("l'indirizzo non deve contenere nome utente o password".into());
    }
    let local = matches!(host, "localhost" | "127.0.0.1");
    match url.scheme() {
        "https" => Ok(url),
        "http" if local => Ok(url),
        _ => Err(format!("«{text}» deve iniziare con https://")),
    }
}

pub fn parse(text: &str) -> Result<Vec<Platform>, ConfigError> {
    let mut out: Vec<Platform> = Vec::new();
    for (i, raw) in text.trim_start_matches('\u{feff}').lines().enumerate() {
        let fail = |message: String| ConfigError { line: i + 1, message };
        let line = raw.trim();
        if line.is_empty() || line.starts_with('#') {
            continue;
        }
        let (name, addresses) = line
            .split_once('=')
            .ok_or_else(|| fail("manca il segno = tra nome e indirizzo".into()))?;
        let name = name.trim();
        let id = id_from_name(name);
        if id.is_empty() {
            return Err(fail("manca il nome della piattaforma".into()));
        }
        // Il nome diventa quello di un collegamento di Windows.
        if name.chars().count() > 60 || name.contains(|c: char| c.is_control() || r#"\/:*?"<>|"#.contains(c)) {
            return Err(fail(format!("il nome «{name}» contiene caratteri non ammessi o è troppo lungo")));
        }
        if out.iter().any(|p| p.id == id) {
            return Err(fail(format!("«{name}» compare due volte")));
        }
        let mut addresses = addresses.split_whitespace();
        let first = addresses.next().ok_or_else(|| fail("manca l'indirizzo".into()))?;
        let url = parse_address(first).map_err(fail)?;
        let mut extra_hosts = Vec::new();
        for extra in addresses {
            let host = parse_address(extra).map_err(fail)?.host_str().unwrap_or_default().to_string();
            if !extra_hosts.contains(&host) {
                extra_hosts.push(host);
            }
        }
        out.push(Platform { id, name: name.to_string(), url, extra_hosts });
    }
    if out.is_empty() {
        return Err(ConfigError { line: 0, message: "Il file non contiene nessuna piattaforma".into() });
    }
    Ok(out)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn reads_the_example() {
        let list = parse(include_str!("../../examples/esempio.argos")).unwrap();
        assert_eq!(list.len(), 3);
        assert_eq!(list[1].id, "magazzino");
        assert_eq!(list[1].url.as_str(), "https://magazzino.example.com/app");
        assert_eq!(list[2].extra_hosts, ["documenti.example.net"]);
    }

    #[test]
    fn accepts_bom_crlf_and_equals_in_the_address() {
        let list = parse("\u{feff}Uno.due = https://a.example/?x=1\r\n\r\n").unwrap();
        assert_eq!(list[0].id, "uno-due");
        assert_eq!(list[0].url.query(), Some("x=1"));
    }

    #[test]
    fn rejects_unsafe_lines_and_says_where() {
        for (text, line) in [
            ("A = http://a.example", 1),
            ("\nA = file:///c:/x", 2),
            ("A = javascript:alert(1)", 1),
            ("A = https://u:p@a.example", 1),
            ("A https://a.example", 1),
            ("A =", 1),
            ("..\\x = https://a.example", 1),
            ("A = https://a.example\na = https://b.example", 2),
        ] {
            assert_eq!(parse(text).unwrap_err().line, line, "{text}");
        }
        assert!(parse("# solo commenti").is_err());
        assert!(parse("Prova = http://localhost:3000").is_ok());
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
