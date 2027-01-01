use super::core::ImageConsumer;
use crate::img::core::CustomPixel;
use anyhow::Result;
use image::{GrayImage, ImageBuffer};
use rxing::common::HybridBinarizer;
use rxing::qrcode::detector::FinderPatternFinder;
use rxing::{BinaryBitmap, DecodeHints, Luma8LuminanceSource, Point};
use std::f32::consts::FRAC_1_SQRT_2;

fn image_buffer_to_luma8<P: CustomPixel>(
    src: &ImageBuffer<P, &[P::Subpixel]>,
) -> Result<Luma8LuminanceSource> {
    let (w, h) = src.dimensions();
    let mut dst = GrayImage::new(w, h);
    for (to, from) in dst.pixels_mut().zip(src.pixels()) {
        *to = from.to_luma8();
    }
    Ok(Luma8LuminanceSource::new(dst.into_raw(), w, h)?)
}

pub struct QrCode;

impl ImageConsumer<bool> for QrCode {
    fn apply<P: CustomPixel>(self, image: &ImageBuffer<P, &[P::Subpixel]>) -> Result<bool> {
        let source = image_buffer_to_luma8(image)?;
        let mut image = BinaryBitmap::new(HybridBinarizer::new(source));
        let hints = DecodeHints::default();
        let patterns = FinderPatternFinder::new(image.get_black_matrix())
            .find(&hints)
            .or_else(|_| {
                image.invert();
                FinderPatternFinder::new(image.get_black_matrix()).find(&hints)
            });
        Ok(patterns.is_ok_and(|info| {
            let top_left = Point::from(info.getTopLeft());
            let top_right = Point::from(info.getTopRight());
            let bottom_left = Point::from(info.getBottomLeft());
            let length = top_right.distance(top_left);
            let epsilon = length * 0.05;
            (bottom_left.distance(top_left) - length).abs() < epsilon
                && (bottom_left.distance(top_right) * FRAC_1_SQRT_2 - length).abs() < epsilon
        }))
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::img::core::Rgb565;
    use rxing::{BarcodeFormat, EncodeHints, Writer, common::BitMatrix, qrcode::QRCodeWriter};

    fn sample_code() -> BitMatrix {
        // A numeric payload and explicit hint avoid probing disabled character encoders.
        let hints = EncodeHints {
            CharacterSet: Some("UTF-8".into()),
            ..Default::default()
        };
        QRCodeWriter
            .encode_with_hints("12345", &BarcodeFormat::QR_CODE, 174, 174, &hints)
            .unwrap()
    }

    fn detect(width: u32, height: u32, mut black: impl FnMut(u32, u32) -> bool) -> bool {
        let mut pixels = Vec::with_capacity((width * height) as usize);
        for y in 0..height {
            for x in 0..width {
                pixels.push(if black(x, y) { 0 } else { u16::MAX });
            }
        }
        let image = ImageBuffer::<Rgb565, _>::from_raw(width, height, pixels.as_slice()).unwrap();
        QrCode.apply(&image).unwrap()
    }

    #[test]
    fn finds_normal_and_inverted_codes() {
        let code = sample_code();
        assert!(detect(174, 174, |x, y| code.get(x, y)));
        assert!(detect(174, 174, |x, y| !code.get(x, y)));
    }

    #[test]
    fn rejects_non_square_finder_arrangements_in_both_polarities() {
        let code = sample_code();
        for inverted in [false, true] {
            // Move the lower finder down without stretching its modules.
            assert!(!detect(174, 190, |x, y| {
                let black = match y {
                    0..87 => code.get(x, y),
                    87..103 => false,
                    _ => code.get(x, y - 16),
                };
                black ^ inverted
            }));
        }
    }

    #[test]
    fn rejects_solid_images_and_noise() {
        for black in [false, true] {
            assert!(!detect(160, 160, |_, _| black));
        }
        let mut seed = 42u32;
        assert!(!detect(160, 160, |_, _| {
            seed = seed.wrapping_mul(1664525).wrapping_add(1013904223);
            seed >> 31 != 0
        }));
    }
}
