//! Numeri di versione e indirizzo dell'ultima release.

/// GitHub porta da qui alla pagina dell'ultima release. A differenza dell'API
/// non ha un limite di richieste per ufficio.
pub const LATEST: &str = "https://github.com/RRimoe/argos/releases/latest";

fn parts(version: &str) -> Option<[u32; 3]> {
    let mut numbers = version.split('.').map(|n| n.parse().ok());
    let found = [numbers.next()??, numbers.next()??, numbers.next()??];
    numbers.next().is_none().then_some(found)
}

pub fn is_newer(candidate: &str, current: &str) -> bool {
    // Una versione di prova (0.3.0-alpha.1) viene prima di quella definitiva.
    let (current, trial) = current.split_once('-').map_or((current, false), |(v, _)| (v, true));
    matches!((parts(candidate), parts(current)), (Some(a), Some(b)) if a > b || trial && a == b)
}

/// La versione nell'indirizzo a cui porta [`LATEST`].
pub fn from_location(location: &str) -> Option<&str> {
    let version = location.rsplit_once("/releases/tag/v")?.1;
    parts(version).map(|_| version)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn compares_numbers_not_text() {
        assert!(is_newer("0.1.10", "0.1.9"));
        assert!(is_newer("1.0.0", "0.9.9"));
        assert!(!is_newer("0.2.0", "0.2.0"));
        assert!(!is_newer("0.1.9", "0.2.0"));
        assert!(!is_newer("altro", "0.2.0"));
        assert!(is_newer("0.3.0", "0.3.0-alpha.5"));
        assert!(is_newer("0.3.1", "0.3.0-alpha.5"));
        assert!(!is_newer("0.2.9", "0.3.0-alpha.5"));
    }

    #[test]
    fn reads_only_release_addresses() {
        assert_eq!(from_location("https://github.com/RRimoe/argos/releases/tag/v0.2.0"), Some("0.2.0"));
        assert_eq!(from_location("https://github.com/RRimoe/argos/releases"), None);
        assert_eq!(from_location("https://github.com/x/releases/tag/v1.2"), None);
        assert_eq!(from_location("https://github.com/x/releases/tag/v1.2.3/../x"), None);
    }
}
