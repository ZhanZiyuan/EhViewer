use crate::parser::utils::unescape;
use crate::regex;
use anyhow::{Context, Result};
use serde::Serialize;
use tl::{Parser, VDom};

#[derive(Serialize)]
pub struct Torrent {
    outdated: bool,
    posted: String,
    size: String,
    seeds: i32,
    peers: i32,
    downloads: i32,
    uploader: String,
    url: String,
    name: String,
}

pub fn parse_torrent_list(dom: &VDom, parser: &Parser) -> Result<Vec<Torrent>> {
    let list = dom.query_selector("table").context("No Table")?.filter_map(|e| {
        let html = e.get(parser)?.inner_html(parser);
        if html.contains("Expunged") {
            None
        } else {
            let grp = regex!("<span( style=\"color:red\")?>([0-9-]+ [0-9:]+)</span>[\\s\\S]+</span> ([0-9.]+ (?i:[KMGT]i?B|B))</td>[\\s\\S]+</span> ([0-9]+)</td>[\\s\\S]+</span> ([0-9]+)</td>[\\s\\S]+</span> ([0-9]+)</td>[\\s\\S]+</span> ([^<]+)</td>[\\s\\S]+onclick=\"document.location='([^\"]+)'[^<]+>([^<]+)</a>").captures(&html)?;
            let name = unescape(&grp[9]).ok()?;
            Some(Torrent {
                outdated: grp.get(1).is_some(),
                posted: grp[2].to_string(),
                size: grp[3].to_string(),
                seeds: grp[4].parse().ok()?,
                peers: grp[5].parse().ok()?,
                downloads: grp[6].parse().ok()?,
                uploader: grp[7].to_string(),
                url: grp[8].to_string(),
                name: name.to_string()
            })
        }
    }).collect::<Vec<Torrent>>();
    Ok(list)
}

#[cfg(test)]
mod tests {
    use super::parse_torrent_list;

    fn table(marker: &str, posted: &str, size: &str) -> String {
        format!(
            r#"<table><tr><td><span{marker}>{posted}</span></td>
            <td><span>Size</span> {size}</td>
            <td><span>Seeds</span> 1</td><td><span>Peers</span> 0</td>
            <td><span>Downloads</span> 2</td><td><span>Uploader</span> example</td>
            <td><a onclick="document.location='https://example.invalid/file.torrent'">sample</a></td>
            </tr></table>"#
        )
    }

    #[test]
    fn keeps_publication_time_and_outdated_marker_for_selection() {
        let input = [
            table("", "2025-04-01 08:15", "1.2 GiB"),
            table(r#" style="color:red""#, "2025-04-01 19:45", "700 MiB"),
            table("", "2025-04-01 20:00", "1 MB"),
            table("", "2025-04-01 21:00", "512 B"),
            table("", "2025-04-01 22:00", "1 TiB").replace("sample", "Expunged"),
        ]
        .concat();
        let dom = tl::parse(&input, tl::ParserOptions::default()).unwrap();
        let entries = parse_torrent_list(&dom, dom.parser()).unwrap();
        assert_eq!(entries[0].posted, "2025-04-01 08:15");
        assert!(!entries[0].outdated);
        assert_eq!(entries[1].posted, "2025-04-01 19:45");
        assert!(entries[1].outdated);
        assert_eq!(entries.len(), 4);
        assert_eq!(entries[2].size, "1 MB");
        assert_eq!(entries[3].size, "512 B");
    }
}
