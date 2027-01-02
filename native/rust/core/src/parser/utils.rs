use quick_xml::escape::{EscapeError, resolve_xml_entity, unescape_with};
use std::borrow::Cow;

pub fn parse_int_lenient(s: &str, default: i32) -> i32 {
    s.replace(",", "").parse().unwrap_or(default)
}

pub fn unescape(raw: &str) -> Result<Cow<'_, str>, EscapeError> {
    unescape_with(raw, resolve_predefined_entity)
}

#[inline]
const fn resolve_predefined_entity(entity: &str) -> Option<&'static str> {
    match entity.as_bytes() {
        b"nbsp" => Some(" "),
        b"times" => Some("×"),
        _ => resolve_xml_entity(entity),
    }
}

#[cfg(test)]
mod tests {
    use super::unescape;

    #[test]
    fn xml_entities_preserve_site_extensions_and_reject_malformed_input() {
        assert_eq!(
            unescape("画廊&nbsp;&amp;&#x65E5;&times;&#49;").unwrap(),
            "画廊 &日×1"
        );
        for bad in ["&unknown;", "&amp", "&#x110000;", "&#xD800;"] {
            assert!(unescape(bad).is_err(), "{bad}");
        }
    }
}
