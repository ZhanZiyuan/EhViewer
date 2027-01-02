#![cfg(feature = "android")]

use super::jvm::jni_throwing;
use super::native::animation::with_decoder;
use crate::img::border::DetectBorder;
use crate::img::core::{CustomPixel, ImageConsumer, Rgb565, Rgba8888, RgbaF16};
use crate::img::qr_code::QrCode;
use anyhow::{Ok, Result, anyhow, ensure};
use image::ImageBuffer;
use jni::JNIEnv;
use jni::objects::JClass;
use jni::sys::{jboolean, jintArray, jlong, jobject};
use jni_fn::jni_fn;
use ndk::bitmap::{Bitmap, BitmapFormat};
use std::ptr::slice_from_raw_parts;

#[jni_fn("com.hippo.ehviewer.image.ImageKt")]
pub fn detectBorder(mut env: JNIEnv, _class: JClass, object: jobject) -> jintArray {
    jni_throwing(&mut env, |env| {
        let slice = use_bitmap_content(env, object, DetectBorder)?;
        let array = env.new_int_array(4)?;
        env.set_int_array_region(&array, 0, &slice)?;
        Ok(array.into_raw())
    })
}

#[jni_fn("com.hippo.ehviewer.image.ImageKt")]
pub fn hasQrCode(mut env: JNIEnv, _class: JClass, object: jobject) -> jboolean {
    jni_throwing(&mut env, |env| {
        Ok(use_bitmap_content(env, object, QrCode)? as jboolean)
    })
}

#[jni_fn("com.hippo.ehviewer.coil.AnimatedWebPDrawableKt")]
pub fn nativeCopyFrameToBitmap(mut env: JNIEnv, _: JClass, decoder: jlong, bitmap: jobject) {
    jni_throwing(&mut env, |env| {
        with_decoder(decoder, |frame| {
            ensure!(!bitmap.is_null(), "Missing WebP bitmap");
            // SAFETY: Kotlin owns this mutable bitmap exclusively until the copy completes.
            let handle = unsafe { Bitmap::from_jni(env.get_raw(), bitmap) };
            let info = handle.info()?;
            ensure!(
                matches!(info.format(), BitmapFormat::RGBA_8888),
                "Expected RGBA_8888"
            );
            let stride = info.stride() as usize;
            let len = frame.output_len(info.width(), info.height(), stride)?;
            let ptr = handle.lock_pixels()?;
            let unlock = PixelUnlock(&handle);
            ensure!(!ptr.is_null(), "Invalid bitmap lock");
            // SAFETY: AndroidBitmapInfo describes the locked allocation, including row padding.
            let dst = unsafe { std::slice::from_raw_parts_mut(ptr.cast(), len) };
            frame.copy_frame(dst, stride)?;
            let result = handle.unlock_pixels();
            std::mem::forget(unlock);
            result?;
            Ok(())
        })
    })
}

fn ptr_as_image<'local, P: CustomPixel>(
    ptr: *const !,
    w: u32,
    h: u32,
) -> ImageBuffer<P, &'local [P::Subpixel]> {
    let size = (w * h * P::CHANNEL_COUNT as u32) as usize;
    let buffer = unsafe { &*slice_from_raw_parts(ptr as *const P::Subpixel, size) };
    ImageBuffer::from_raw(w, h, buffer).unwrap()
}

struct PixelUnlock<'a>(&'a Bitmap);
impl Drop for PixelUnlock<'_> {
    fn drop(&mut self) {
        let _ = self.0.unlock_pixels();
    }
}

pub fn use_bitmap_content<R, F: ImageConsumer<R>>(
    env: &mut JNIEnv,
    bitmap: jobject,
    f: F,
) -> Result<R> {
    // SAFETY: kotlin caller must ensure bitmap is valid.
    let handle = unsafe { Bitmap::from_jni(env.get_raw(), bitmap) };

    let info = handle.info()?;
    let (w, h, format) = (info.width(), info.height(), info.format());
    let p = handle.lock_pixels()? as *const !;
    let unlock = PixelUnlock(&handle);
    let result = match format {
        BitmapFormat::RGBA_8888 => f.apply(&ptr_as_image::<Rgba8888>(p, w, h)),
        BitmapFormat::RGB_565 => f.apply(&ptr_as_image::<Rgb565>(p, w, h)),
        BitmapFormat::RGBA_F16 => f.apply(&ptr_as_image::<RgbaF16>(p, w, h)),
        _ => Err(anyhow!("Unsupported bitmap format")),
    };
    let unlocked = handle.unlock_pixels();
    std::mem::forget(unlock);
    unlocked?;
    result
}
