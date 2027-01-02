use anyhow::{Result, anyhow, ensure};
use libwebp_sys::{
    MODE_rgbA, WebPAnimDecoder, WebPAnimDecoderDelete, WebPAnimDecoderGetInfo,
    WebPAnimDecoderGetNext, WebPAnimDecoderHasMoreFrames, WebPAnimDecoderNew,
    WebPAnimDecoderOptions, WebPAnimDecoderReset, WebPAnimInfo, WebPData, WebPGetInfo,
};
use std::mem::{MaybeUninit, zeroed};
use std::ptr::{NonNull, null_mut};

// Two decoder canvases and at most two app-owned RGBA outputs.
const MAX_PIXELS: usize = 16 * 1024 * 1024;

fn row_bytes(width: u32, height: u32) -> Result<usize> {
    ensure!(
        width > 0 && height > 0 && u64::from(width) * u64::from(height) <= MAX_PIXELS as u64,
        "Invalid animation dimensions"
    );
    Ok(width as usize * 4)
}

pub struct Animation {
    decoder: NonNull<WebPAnimDecoder>,
    info: WebPAnimInfo,
    pixels: Option<NonNull<u8>>,
    timestamp: i32,
}

// SAFETY: libwebp decoders have no thread affinity. Access is serialized by
// exclusive borrows and the owner keeps the immutable source alive across moves.
unsafe impl Send for Animation {}

impl Drop for Animation {
    fn drop(&mut self) {
        // SAFETY: this is the unique owner, including on initialization failures.
        unsafe { WebPAnimDecoderDelete(self.decoder.as_ptr()) };
    }
}

impl Animation {
    /// # Safety
    /// Keep the input allocation readable and unchanged until this decoder is dropped.
    pub unsafe fn open(data: &[u8]) -> Result<Self> {
        let (mut width, mut height) = (0, 0);
        // SAFETY: both outputs are live and data remains readable per the caller contract.
        ensure!(
            unsafe { WebPGetInfo(data.as_ptr(), data.len(), &mut width, &mut height) } != 0,
            "Invalid WebP header"
        );
        row_bytes(width as u32, height as u32)?;
        let webp_data = WebPData {
            bytes: data.as_ptr(),
            size: data.len(),
        };
        let options = WebPAnimDecoderOptions {
            color_mode: MODE_rgbA, // Premultiplied alpha, matching Android RGBA_8888.
            use_threads: 1,
            padding: [0; 7],
        };
        let decoder = NonNull::new(unsafe { WebPAnimDecoderNew(&webp_data, &options) })
            .ok_or_else(|| anyhow!("Cannot create WebP decoder"))?;
        let mut animation = Self {
            decoder,
            info: unsafe { zeroed() },
            pixels: None,
            timestamp: 0,
        };
        ensure!(
            unsafe { WebPAnimDecoderGetInfo(decoder.as_ptr(), &mut animation.info) } != 0
                && animation.info.canvas_width == width as u32
                && animation.info.canvas_height == height as u32
                && animation.info.frame_count > 0,
            "Invalid WebP canvas"
        );
        Ok(animation)
    }

    pub fn packed_info(&self) -> u64 {
        (self.info.canvas_width as u64) << 40
            | (self.info.canvas_height as u64) << 16
            | (self.info.loop_count as u64)
    }

    /// Advance once. The canvas remains readable for any number of output attempts.
    pub fn advance(&mut self, reset: bool) -> Result<(i32, bool)> {
        self.pixels = None;
        let dec = self.decoder.as_ptr();
        let mut buf = null_mut();
        let mut timestamp = 0;
        // SAFETY: exclusive access, live source, no output borrow survives this call.
        unsafe {
            if reset || WebPAnimDecoderHasMoreFrames(dec) == 0 {
                WebPAnimDecoderReset(dec);
                self.timestamp = 0;
            }
            ensure!(
                WebPAnimDecoderGetNext(dec, &mut buf, &mut timestamp) != 0
                    && !buf.is_null()
                    && timestamp >= self.timestamp,
                "Invalid WebP frame"
            );
            let duration = timestamp - self.timestamp;
            self.pixels = NonNull::new(buf);
            self.timestamp = timestamp;
            Ok((duration, WebPAnimDecoderHasMoreFrames(dec) == 0))
        }
    }

    pub fn output_len(&self, width: u32, height: u32, stride: usize) -> Result<usize> {
        ensure!(
            width == self.info.canvas_width && height == self.info.canvas_height,
            "Mismatched WebP output dimensions"
        );
        let row = row_bytes(width, height)?;
        ensure!(
            stride >= row && stride.is_multiple_of(4),
            "Invalid RGBA stride"
        );
        stride
            .checked_mul(height as usize)
            .filter(|&length| length <= MAX_PIXELS * 4)
            .ok_or_else(|| anyhow!("WebP output exceeds frame budget"))
    }

    pub fn copy_frame(&self, dst: &mut [MaybeUninit<u8>], stride: usize) -> Result<()> {
        let (w, h) = (self.info.canvas_width, self.info.canvas_height);
        let size = self.output_len(w, h, stride)?;
        ensure!(dst.len() >= size, "Short WebP output");
        let pixels = self
            .pixels
            .ok_or_else(|| anyhow!("No decoded WebP frame"))?;
        let row = row_bytes(w, h)?;
        // SAFETY: GetNext supplies a packed canvas valid until the next advance or drop.
        let src = unsafe { std::slice::from_raw_parts(pixels.as_ptr(), row * h as usize) };
        if stride == row {
            dst[..size].write_copy_of_slice(src);
        } else {
            for (src, dst) in src
                .chunks_exact(row)
                .zip(dst[..size].chunks_exact_mut(stride))
            {
                dst[..row].write_copy_of_slice(src);
            }
        }
        Ok(())
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn bound_canvases_before_creating_a_decoder() {
        assert!(row_bytes(4096, 4096).is_ok());
        for (w, h) in [(4097, 4096), (0, 1), (1, 0), (u32::MAX, u32::MAX)] {
            assert!(row_bytes(w, h).is_err());
        }
    }
}
