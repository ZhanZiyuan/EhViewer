use ehviewer_core::archive::{ArchiveSession, Limits, ZipWriter};
use libwebp_sys::{WebPDecodeRGBAInto, WebPEncodeLosslessRGBA, WebPFree};
use std::{
    fs::{self, File},
    path::PathBuf,
};

#[link(name = "webp")]
#[link(name = "webpdemux")]
unsafe extern "C" {}

fn lossless(pixel: [u8; 4]) -> Vec<u8> {
    let mut ptr = std::ptr::null_mut();
    // SAFETY: a single RGBA pixel is exactly one four-byte row.
    unsafe {
        let len = WebPEncodeLosslessRGBA(pixel.as_ptr(), 1, 1, 4, &mut ptr);
        assert!(len > 0 && !ptr.is_null());
        let bytes = std::slice::from_raw_parts(ptr, len).to_vec();
        WebPFree(ptr.cast());
        bytes
    }
}

struct Scratch(PathBuf);

impl Drop for Scratch {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn multilingual_zip_flags_order_decode_and_export() {
    // SAFETY: a null argument only queries the current thread's locale.
    let current_locale = || unsafe { libc::uselocale(std::ptr::null_mut()) };
    let caller = current_locale();
    let path = std::env::temp_dir().join(format!("ehviewer-zip-names-{}", std::process::id()));
    fs::create_dir(&path).unwrap();
    let dir = Scratch(path);
    let input = dir.0.join("input");
    let archive = dir.0.join("pages.cbz");
    let mut writer = ZipWriter::new(File::create(&archive).unwrap()).unwrap();
    for n in [10, 2, 1] {
        fs::write(&input, lossless([n, 20, 30, 255])).unwrap();
        writer
            .append(
                &mut File::open(&input).unwrap(),
                &format!("画集/ページ第{n}页.webp"),
            )
            .unwrap();
    }
    fs::write(&input, b"<ComicInfo/>").unwrap();
    writer
        .append(&mut File::open(&input).unwrap(), "ComicInfo.xml")
        .unwrap();
    writer.finish().unwrap();
    assert_eq!(current_locale(), caller);
    let original = fs::read(&archive).unwrap();
    for (flagged, legacy) in [
        (None, false),
        (Some(true), false),
        (Some(false), false),
        (Some(false), true),
    ] {
        let mut bytes = original.clone();
        // Change bit 11 in both headers without touching the payload, sizes or CRC.
        for (magic, flag, name) in [(b"PK\x03\x04", 7, 30), (b"PK\x01\x02", 9, 46)] {
            let mut updated = 0;
            for i in 0..bytes.len() - name {
                if &bytes[i..i + 4] != magic || !bytes[i + name..].starts_with("画集/".as_bytes())
                {
                    continue;
                }
                updated += 1;
                match flagged {
                    Some(true) => bytes[i + flag] |= 8,
                    Some(false) => bytes[i + flag] &= !8,
                    None => (),
                }
                if legacy {
                    // An unmarked non-UTF-8 component must not force conversion of every entry.
                    bytes[i + name..i + name + 6].copy_from_slice(b"\x89\xe6\x8f\x57ab");
                }
            }
            assert_eq!(updated, 3);
        }
        fs::write(&archive, bytes).unwrap();
        let file = File::open(&archive).unwrap();
        let size = file.metadata().unwrap().len();
        // SAFETY: this session and all page leases drop before the next rewrite.
        let session = unsafe { ArchiveSession::open(file, size, true, Limits::default()) }.unwrap();
        assert_eq!(current_locale(), caller);
        assert_eq!(session.len(), 3);
        for (index, n) in [1, 2, 10].into_iter().enumerate() {
            assert_eq!(session.extension(index).unwrap(), "webp");
            let page = session.extract_readonly(index).unwrap();
            let mut exported = Vec::new();
            session.extract_to(index, &mut exported).unwrap();
            assert_eq!(exported, page.as_slice());
            let mut pixel = [0; 4];
            // SAFETY: decode into a bounded one-pixel destination.
            let decoded = unsafe {
                WebPDecodeRGBAInto(exported.as_ptr(), exported.len(), pixel.as_mut_ptr(), 4, 4)
            };
            assert!(!decoded.is_null());
            assert_eq!(pixel, [n, 20, 30, 255]);
        }
    }
}
