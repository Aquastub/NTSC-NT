//! JNI bridge: ntsc-rs (CPU, SIMD, multi-thread) <-> Android.
//! Frame in : RGBA8888 direct ByteBuffer (from CameraX ImageAnalysis)
//! Frame out: RGBA8888 direct ByteBuffer, already rotated upright (+ optional mirror)

use std::panic::{catch_unwind, AssertUnwindSafe};
use std::sync::Mutex;

use jni::objects::{JByteBuffer, JClass, JString};
use jni::sys::{jboolean, jfloat, jint, jlong, JNI_FALSE, JNI_TRUE};
use jni::JNIEnv;

use ntsc_rs::settings::{SettingsList, VHSTapeSpeed};
use ntsc_rs::yiq_fielding::Rgbx;
use ntsc_rs::NtscEffect;

struct Engine {
    effect: NtscEffect,
    list: SettingsList<NtscEffect>,
    frame: usize,
}

fn set_param(e: &mut NtscEffect, id: i32, v: f32) {
    let c = v.clamp(0.0, 1.0);
    match id {
        0 => e.snow_intensity = c.powi(3) * 0.02,
        1 => e.luma_smear = c,
        2 => {
            e.composite_noise.enabled = c > 0.002;
            e.composite_noise.settings.intensity = c * c * 0.5;
        }
        3 => {
            e.chroma_noise.enabled = c > 0.002;
            e.chroma_noise.settings.intensity = c * c;
        }
        4 => e.chroma_phase_noise_intensity = c * c * 0.05,
        5 => {
            e.head_switching.enabled = c > 0.02;
            e.head_switching.settings.height = (c * 24.0).round() as i32;
            e.head_switching.settings.horiz_shift = c * 100.0;
        }
        6 => {
            e.tracking_noise.enabled = c > 0.02;
            let s = &mut e.tracking_noise.settings;
            s.height = (c * 60.0).round() as i32;
            s.noise_intensity = c;
            s.snow_intensity = c * 0.1;
            s.wave_intensity = c * 30.0;
        }
        7 => {
            e.vhs_settings.enabled = true;
            e.vhs_settings.settings.edge_wave.enabled = c > 0.02;
            e.vhs_settings.settings.edge_wave.settings.intensity = c * 10.0;
        }
        8 => {
            e.ringing.enabled = c > 0.02;
            e.ringing.settings.intensity = c * 8.0;
        }
        9 => {
            e.vhs_settings.enabled = true;
            e.vhs_settings.settings.chroma_loss = c.powi(3) * 0.05;
        }
        10 => {
            // raw value: 0 = none, 1 = SP, 2 = LP, 3 = EP
            e.vhs_settings.enabled = true;
            e.vhs_settings.settings.tape_speed = match v.round() as i32 {
                0 => VHSTapeSpeed::NONE,
                1 => VHSTapeSpeed::SP,
                2 => VHSTapeSpeed::LP,
                _ => VHSTapeSpeed::EP,
            };
        }
        11 => {
            e.vhs_settings.enabled = true;
            e.vhs_settings.settings.sharpen.enabled = c > 0.02;
            e.vhs_settings.settings.sharpen.settings.intensity = c * 3.0;
        }
        _ => {}
    }
}

/// Rotate clockwise by `rot` degrees (0/90/180/270), optionally mirror horizontally
/// (after rotation), writing tightly-packed RGBA into `dst`. Alpha forced to 255.
fn rotate_into(
    src: &[u8],
    stride: usize,
    w: usize,
    h: usize,
    rot: i32,
    mirror: bool,
    dst: &mut [u8],
) -> (usize, usize) {
    let (dw, dh) = if rot == 90 || rot == 270 { (h, w) } else { (w, h) };
    for yd in 0..dh {
        let drow = &mut dst[yd * dw * 4..(yd + 1) * dw * 4];
        for xd in 0..dw {
            let xm = if mirror { dw - 1 - xd } else { xd };
            let (xs, ys) = match rot {
                90 => (yd, h - 1 - xm),
                180 => (w - 1 - xm, h - 1 - yd),
                270 => (w - 1 - yd, xm),
                _ => (xm, yd),
            };
            let s = ys * stride + xs * 4;
            let d = xd * 4;
            drow[d] = src[s];
            drow[d + 1] = src[s + 1];
            drow[d + 2] = src[s + 2];
            drow[d + 3] = 255;
        }
    }
    (dw, dh)
}

unsafe fn engine<'a>(h: jlong) -> Option<&'a Mutex<Engine>> {
    if h == 0 { None } else { Some(unsafe { &*(h as *const Mutex<Engine>) }) }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ntscandroid_app_NtscNative_create<'l>(
    _env: JNIEnv<'l>,
    _cls: JClass<'l>,
) -> jlong {
    let e = Engine { effect: NtscEffect::default(), list: SettingsList::new(), frame: 0 };
    Box::into_raw(Box::new(Mutex::new(e))) as jlong
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ntscandroid_app_NtscNative_destroy<'l>(
    _env: JNIEnv<'l>,
    _cls: JClass<'l>,
    handle: jlong,
) {
    if handle != 0 {
        drop(unsafe { Box::from_raw(handle as *mut Mutex<Engine>) });
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ntscandroid_app_NtscNative_setParam<'l>(
    _env: JNIEnv<'l>,
    _cls: JClass<'l>,
    handle: jlong,
    id: jint,
    value: jfloat,
) {
    if let Some(m) = unsafe { engine(handle) } {
        if let Ok(mut e) = m.lock() {
            set_param(&mut e.effect, id, value);
        }
    }
}

/// Load a preset exported by the desktop ntsc-rs app (JSON, "version": 1).
#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ntscandroid_app_NtscNative_loadPresetJson<'l>(
    mut env: JNIEnv<'l>,
    _cls: JClass<'l>,
    handle: jlong,
    json: JString<'l>,
) -> jboolean {
    let Some(m) = (unsafe { engine(handle) }) else { return JNI_FALSE };
    let Ok(js) = env.get_string(&json) else { return JNI_FALSE };
    let text: String = js.into();
    let Ok(mut e) = m.lock() else { return JNI_FALSE };
    match e.list.from_json(&text) {
        Ok(effect) => {
            e.effect = effect;
            JNI_TRUE
        }
        Err(_) => JNI_FALSE,
    }
}

#[unsafe(no_mangle)]
pub extern "system" fn Java_com_ntscandroid_app_NtscNative_process<'l>(
    env: JNIEnv<'l>,
    _cls: JClass<'l>,
    handle: jlong,
    src: JByteBuffer<'l>,
    src_stride: jint,
    w: jint,
    h: jint,
    rotation: jint,
    mirror: jboolean,
    dst: JByteBuffer<'l>,
) -> jboolean {
    let result = catch_unwind(AssertUnwindSafe(|| -> Option<()> {
        let m = unsafe { engine(handle) }?;
        let (w, h, stride) = (w as usize, h as usize, src_stride as usize);
        if w == 0 || h == 0 || stride < w * 4 {
            return None;
        }
        let sp = env.get_direct_buffer_address(&src).ok()?;
        let sc = env.get_direct_buffer_capacity(&src).ok()?;
        let dp = env.get_direct_buffer_address(&dst).ok()?;
        let dc = env.get_direct_buffer_capacity(&dst).ok()?;
        if sp.is_null() || dp.is_null() || sc < (h - 1) * stride + w * 4 || dc < w * h * 4 {
            return None;
        }
        let src = unsafe { std::slice::from_raw_parts(sp as *const u8, sc) };
        let dst = unsafe { std::slice::from_raw_parts_mut(dp, dc) };

        let (dw, dh) = rotate_into(src, stride, w, h, rotation.rem_euclid(360), mirror != 0, dst);
        let frame_bytes = dw * dh * 4;

        let mut eng = m.lock().ok()?;
        let frame = eng.frame;
        eng.frame = eng.frame.wrapping_add(1);
        eng.effect.apply_effect_to_buffer::<Rgbx, u8>(
            ntsc_rs::ctx::global(),
            (dw, dh),
            &mut dst[..frame_bytes],
            frame,
            [1.0, 1.0],
        );
        for px in dst[..frame_bytes].chunks_exact_mut(4) {
            px[3] = 255;
        }
        Some(())
    }));
    if matches!(result, Ok(Some(()))) { JNI_TRUE } else { JNI_FALSE }
}
