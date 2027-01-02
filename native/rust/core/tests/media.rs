use ehviewer_core::archive::{ArchiveSession, Limits, ZipWriter};
use ehviewer_core::img::webp::Animation;
use libwebp_sys::{WebPDecodeRGBAInto, WebPEncodeLosslessRGBA, WebPFree};
use std::mem::MaybeUninit;
use std::{
    fs::{self, File},
    path::PathBuf,
};

#[link(name = "webp")]
#[link(name = "webpdemux")]
unsafe extern "C" {}

fn lossless(pixel: [u8; 4], edge: i32) -> Vec<u8> {
    let pixels = pixel.repeat((edge * edge) as usize);
    let mut ptr = std::ptr::null_mut();
    // SAFETY: the generated input contains edge rows of tightly packed RGBA pixels.
    unsafe {
        let len = WebPEncodeLosslessRGBA(pixels.as_ptr(), edge, edge, edge * 4, &mut ptr);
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
        fs::write(&input, lossless([n, 20, 30, 255], 1)).unwrap();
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

fn animation() -> Vec<u8> {
    fn chunk(id: &[u8; 4], bytes: &[u8]) -> Vec<u8> {
        let mut data = id.to_vec();
        data.extend((bytes.len() as u32).to_le_bytes());
        data.extend(bytes);
        if bytes.len() % 2 == 1 {
            data.push(0);
        }
        data
    }
    let mut riff = b"WEBP".to_vec();
    // A two-by-two canvas, two loops and three unblended frames.
    riff.extend(chunk(b"VP8X", &[0x12, 0, 0, 0, 1, 0, 0, 1, 0, 0]));
    riff.extend(chunk(b"ANIM", &[0, 0, 0, 0, 2, 0]));
    for (ms, alpha) in [(17, 255), (40, 128), (9, 0)] {
        let mut frame = vec![0, 0, 0, 0, 0, 0, 1, 0, 0, 1, 0, 0, ms, 0, 0, 2];
        frame.extend(&lossless([255, 0, 0, alpha], 2)[12..]);
        riff.extend(chunk(b"ANMF", &frame));
    }
    chunk(b"RIFF", &riff)
}

#[test]
fn animation_retries_the_same_canvas_and_preserves_padding() {
    let data = animation();
    // SAFETY: data outlives both decoders and is never mutated.
    let mut decoder = unsafe { Animation::open(&data) }.unwrap();
    let mut reference = unsafe { Animation::open(&data) }.unwrap();
    assert_eq!(decoder.packed_info(), (2 << 40) | (2 << 16) | 2);
    assert!(decoder.output_len(2, 3, 8).is_err());
    for stride in [0, 4, 9, usize::MAX - 3, 64 * 1024 * 1024] {
        assert!(decoder.output_len(2, 2, stride).is_err());
    }
    let mut tight = [MaybeUninit::new(0); 16];
    assert!(decoder.copy_frame(&mut tight, 8).is_err());
    for _ in 0..2 {
        for (ms, alpha, last) in [(17, 255, false), (40, 128, false), (9, 0, true)] {
            assert_eq!(decoder.advance(false).unwrap(), (ms, last));
            assert_eq!(reference.advance(false).unwrap(), (ms, last));
            reference.copy_frame(&mut tight, 8).unwrap();
            let mut padded = [MaybeUninit::new(0x7f); 24];
            assert!(decoder.copy_frame(&mut padded[..23], 12).is_err());
            decoder.copy_frame(&mut padded, 12).unwrap();
            let mut retry = [MaybeUninit::new(0); 16];
            decoder.copy_frame(&mut retry, 8).unwrap();
            // SAFETY: every byte, including padding, was initialized above.
            let expected = tight.map(|b| unsafe { b.assume_init() });
            assert_eq!(expected, [alpha, 0, 0, alpha].repeat(4).as_slice());
            assert_eq!(retry.map(|b| unsafe { b.assume_init() }), expected);
            for row in padded.map(|b| unsafe { b.assume_init() }).chunks_exact(12) {
                assert_eq!(&row[..8], &expected[..8]);
                assert_eq!(&row[8..], &[0x7f; 4]);
            }
        }
    }
    assert_eq!(decoder.advance(false).unwrap(), (17, false));
    assert_eq!(decoder.advance(true).unwrap(), (17, false));
    assert_eq!(decoder.advance(false).unwrap(), (40, false));
    assert!(unsafe { Animation::open(&data[..12]) }.is_err());
}
