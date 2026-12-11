//! JNI bridge between SamFlix's player and libdovi (the `dolby_vision` crate's C API).
//!
//! One call per RPU: parse the HEVC UNSPEC62 NAL unit, read its header (profile, FEL/MEL),
//! convert it to Profile 8.1 (mode 2) and write the NAL unit back, emulation prevention
//! included. Nothing else crosses the boundary, and nothing here can take the app down: a
//! panic or any libdovi error is reported as a failed RPU.

use std::ffi::CStr;
use std::os::raw::c_char;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::cell::RefCell;

use jni_sys::{jbyteArray, jclass, jint, jintArray, jsize, JNIEnv};

// libdovi's C API, as declared in its header (libdovi/rpu_parser.h, libdovi 3.4.0). The
// functions are compiled into this library from the dolby_vision crate with its "capi" feature.
use dolby_vision as _;

#[repr(C)]
struct RpuOpaque {
    _private: [u8; 0],
}

#[repr(C)]
struct Data {
    data: *const u8,
    len: usize,
}

extern "C" {
    fn dovi_parse_unspec62_nalu(buf: *const u8, len: usize) -> *mut RpuOpaque;
    fn dovi_rpu_free(ptr: *mut RpuOpaque);
    fn dovi_rpu_get_error(ptr: *const RpuOpaque) -> *const c_char;
    fn dovi_rpu_get_header(ptr: *const RpuOpaque) -> *const HeaderStart;
    fn dovi_rpu_free_header(ptr: *const HeaderStart);
    fn dovi_convert_rpu_with_mode(ptr: *mut RpuOpaque, mode: u8) -> i32;
    fn dovi_write_unspec62_nalu(ptr: *mut RpuOpaque) -> *const Data;
    fn dovi_data_free(data: *const Data);
}

/// The start of libdovi's C header struct (`RpuDataHeader`, #[repr(C)]): only the two fields
/// read here. The struct is allocated and freed by libdovi; this view never outlives it.
#[repr(C)]
struct HeaderStart {
    guessed_profile: u8,
    el_type: *const c_char,
}

thread_local! {
    /// The RPU being converted, reused from call to call (no allocation per frame).
    static INPUT: RefCell<Vec<u8>> = RefCell::new(Vec::with_capacity(4096));
}

/// Result codes (also in Dovi.kt).
const FAILED: jint = -1;
const OUT_TOO_SMALL: jint = -2;

/// The conversion itself, on plain bytes: what the JNI entry point and the host test share.
/// Returns the converted NAL unit (0x7C01 header, escaped) and (profile, el type: 0 none,
/// 1 MEL, 2 FEL), or an error message.
pub fn convert_rpu(nal: &[u8]) -> Result<(Vec<u8>, u8, u8), String> {
    unsafe {
        let rpu = dovi_parse_unspec62_nalu(nal.as_ptr(), nal.len());
        if rpu.is_null() {
            return Err("parse returned nothing".into());
        }
        let error = |rpu: *mut RpuOpaque| {
            let e = dovi_rpu_get_error(rpu);
            if e.is_null() { "unknown".to_string() } else { CStr::from_ptr(e).to_string_lossy().into_owned() }
        };
        if !dovi_rpu_get_error(rpu).is_null() {
            let e = error(rpu);
            dovi_rpu_free(rpu);
            return Err(e);
        }
        let (mut profile, mut el) = (0u8, 0u8);
        let header = dovi_rpu_get_header(rpu);
        if !header.is_null() {
            let h = &*header;
            profile = h.guessed_profile;
            if !h.el_type.is_null() {
                el = match CStr::from_ptr(h.el_type).to_bytes() {
                    b"FEL" => 2,
                    b"MEL" => 1,
                    _ => 0,
                };
            }
            dovi_rpu_free_header(header);
        }
        if dovi_convert_rpu_with_mode(rpu, 2) != 0 {
            let e = error(rpu);
            dovi_rpu_free(rpu);
            return Err(e);
        }
        let data = dovi_write_unspec62_nalu(rpu);
        if data.is_null() {
            let e = error(rpu);
            dovi_rpu_free(rpu);
            return Err(e);
        }
        let out = std::slice::from_raw_parts((*data).data, (*data).len).to_vec();
        dovi_data_free(data);
        dovi_rpu_free(rpu);
        Ok((out, profile, el))
    }
}

/// `Dovi.nativeConvert(src, off, len, out, info)`: converts the RPU NAL unit at src[off, off+len)
/// into `out` (from index 0) and returns its length; FAILED, or OUT_TOO_SMALL with the size
/// needed in info[2]. info[0] = source profile, info[1] = 0 none / 1 MEL / 2 FEL.
#[no_mangle]
pub unsafe extern "system" fn Java_tv_plexflix_app_player_dovi_Dovi_nativeConvert(
    env: *mut JNIEnv, _class: jclass, src: jbyteArray, off: jint, len: jint, out: jbyteArray, info: jintArray,
) -> jint {
    catch_unwind(AssertUnwindSafe(|| {
        let f = &**env;
        if off < 0 || len <= 0 {
            return FAILED;
        }
        let result = INPUT.with(|buf| {
            let mut buf = buf.borrow_mut();
            buf.resize(len as usize, 0);
            (f.GetByteArrayRegion.unwrap())(env, src, off as jsize, len as jsize, buf.as_mut_ptr() as *mut i8);
            if (f.ExceptionCheck.unwrap())(env) != 0 {
                return Err("bad range".to_string());
            }
            convert_rpu(&buf)
        });
        match result {
            Ok((nal, profile, el)) => {
                let mut meta = [profile as jint, el as jint, nal.len() as jint];
                (f.SetIntArrayRegion.unwrap())(env, info, 0, 3, meta.as_mut_ptr());
                if nal.len() as jint > (f.GetArrayLength.unwrap())(env, out) {
                    return OUT_TOO_SMALL;
                }
                (f.SetByteArrayRegion.unwrap())(env, out, 0, nal.len() as jsize, nal.as_ptr() as *const i8);
                nal.len() as jint
            }
            Err(_) => FAILED,
        }
    }))
    .unwrap_or(FAILED)
}

/// `Dovi.nativeVersion()`: the libdovi version this was built with (to check the library loaded).
#[no_mangle]
pub unsafe extern "system" fn Java_tv_plexflix_app_player_dovi_Dovi_nativeVersion(_env: *mut JNIEnv, _class: jclass) -> jint {
    30400 // libdovi 3.4.0
}
