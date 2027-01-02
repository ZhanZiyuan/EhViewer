use super::{Sessions, jni_throwing};
use anyhow::{Result, anyhow, ensure};
use ehviewer_core::img::webp::Animation;
use jni::{
    JNIEnv,
    objects::{GlobalRef, JByteBuffer, JClass},
    sys::{jboolean, jlong},
};
use jni_fn::jni_fn;
use std::sync::{Arc, LazyLock, Mutex};

// Drop the decoder before releasing the direct buffer. Archive mappings additionally
// require Image to retain the source lease until its drawable has been closed.
struct Decoder {
    animation: Mutex<Animation>,
    _source: GlobalRef,
}

static DECODERS: LazyLock<Mutex<Sessions<Decoder>>> =
    LazyLock::new(|| Mutex::new(Sessions::new(usize::MAX)));

pub(in crate::ffi) fn with_decoder<T>(
    id: jlong,
    op: impl FnOnce(&mut Animation) -> Result<T>,
) -> Result<T> {
    let decoder = DECODERS
        .lock()
        .map_err(|_| anyhow!("Decoder registry poisoned"))?
        .get(id)?;
    let mut animation = decoder
        .animation
        .lock()
        .map_err(|_| anyhow!("Decoder poisoned"))?;
    op(&mut animation)
}

#[jni_fn("com.hippo.ehviewer.coil.AnimatedWebPDrawableKt")]
pub fn nativeCreateDecoder(mut env: JNIEnv, _: JClass, buffer: JByteBuffer) -> jlong {
    jni_throwing(&mut env, |env| {
        let source = env.new_global_ref(&buffer)?;
        let ptr = env.get_direct_buffer_address(&buffer)?;
        let len = env.get_direct_buffer_capacity(&buffer)?;
        ensure!(
            !ptr.is_null() && len > 0 && len <= isize::MAX as usize,
            "Invalid WebP input"
        );
        // SAFETY: immutable direct view, pinned by source and the caller's lease.
        let animation = unsafe { Animation::open(std::slice::from_raw_parts(ptr, len)) }?;
        let decoder = Arc::new(Decoder {
            animation: Mutex::new(animation),
            _source: source,
        });
        DECODERS
            .lock()
            .map_err(|_| anyhow!("Decoder registry poisoned"))?
            .add(decoder)
    })
}

#[jni_fn("com.hippo.ehviewer.coil.AnimatedWebPDrawableKt")]
pub fn nativeGetImageInfo(mut env: JNIEnv, _: JClass, decoder: jlong) -> jlong {
    jni_throwing(&mut env, |_| {
        with_decoder(decoder, |a| Ok(a.packed_info() as jlong))
    })
}

#[jni_fn("com.hippo.ehviewer.coil.AnimatedWebPDrawableKt")]
pub fn nativeAdvanceFrame(mut env: JNIEnv, _: JClass, decoder: jlong, reset: jboolean) -> jlong {
    jni_throwing(&mut env, |_| {
        with_decoder(decoder, |a| {
            let (duration, last) = a.advance(reset != 0)?;
            Ok(i64::from(duration) | (i64::from(last) << 32))
        })
    })
}

#[jni_fn("com.hippo.ehviewer.coil.AnimatedWebPDrawableKt")]
pub fn nativeDestroyDecoder(mut env: JNIEnv, _: JClass, decoder: jlong) {
    jni_throwing(&mut env, |_| {
        let retired = DECODERS
            .lock()
            .map_err(|_| anyhow!("Decoder registry poisoned"))?
            .remove(decoder);
        drop(retired);
        Ok(())
    })
}
