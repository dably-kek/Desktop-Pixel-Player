//! C ABI boundary for future Kotlin/JNI/JNA integration.
//!
//! This module is feature-gated (`ffi_c`) and intentionally isolated from
//! PyO3/Python bindings. It exposes a small opaque-handle API over `core`.
//!
//! Ownership rules:
//! - Strings returned by this API are heap-allocated C strings and MUST be
//!   released with `pixel_core_string_free`.
//! - `PixelCoreHandle` MUST be released with `pixel_core_destroy`.
//! - Input pointers are borrowed; this API never takes ownership of them.
//! - On error, out-pointers are set to null (or left unchanged only when
//!   documented) and the thread-local error message is set.

use std::cell::RefCell;
use std::ffi::{CStr, CString};
use std::os::raw::c_char;
use std::panic::{catch_unwind, AssertUnwindSafe};
use std::ptr;

use crate::core;

pub const PIXEL_CORE_OK: i32 = 0;
pub const PIXEL_CORE_ERR_NOT_FOUND: i32 = 1;
pub const PIXEL_CORE_ERR_INVALID_ARGUMENT: i32 = 2;
pub const PIXEL_CORE_ERR_INTERNAL: i32 = 3;
pub const PIXEL_CORE_ERR_PANIC: i32 = 4;

pub struct PixelCoreHandle {
    inner: core::Core,
}

thread_local! {
    static LAST_ERROR: RefCell<CString> = RefCell::new(CString::new("").unwrap());
}

fn set_last_error(msg: impl Into<String>) {
    let msg = msg.into().replace('\0', "\\0");
    let c = CString::new(msg).unwrap_or_else(|_| CString::new("invalid error message").unwrap());
    LAST_ERROR.with(|slot| *slot.borrow_mut() = c);
}

fn clear_last_error() {
    set_last_error("");
}

fn cstr_to_string(ptr_: *const c_char, name: &str) -> Result<String, String> {
    if ptr_.is_null() {
        return Err(format!("{name} is null"));
    }
    // SAFETY: caller provides a valid NUL-terminated C string pointer.
    let s = unsafe { CStr::from_ptr(ptr_) };
    Ok(s.to_string_lossy().into_owned())
}

fn write_out_string(out: *mut *mut c_char, value: String) -> i32 {
    if out.is_null() {
        set_last_error("output pointer is null");
        return PIXEL_CORE_ERR_INVALID_ARGUMENT;
    }
    let value = value.replace('\0', "\\0");
    match CString::new(value) {
        Ok(c) => {
            // SAFETY: out is non-null and writable by contract.
            unsafe { *out = c.into_raw() };
            PIXEL_CORE_OK
        }
        Err(e) => {
            set_last_error(format!("string contains NUL: {e}"));
            PIXEL_CORE_ERR_INVALID_ARGUMENT
        }
    }
}

fn guard<F>(f: F) -> i32
where
    F: FnOnce() -> i32,
{
    match catch_unwind(AssertUnwindSafe(f)) {
        Ok(code) => code,
        Err(_) => {
            set_last_error("panic caught at FFI boundary");
            PIXEL_CORE_ERR_PANIC
        }
    }
}

/// Returns the last error message for the current thread.
///
/// Ownership: returned pointer must be freed with `pixel_core_string_free`.
/// Never returns null.
#[no_mangle]
pub extern "C" fn pixel_core_last_error_message() -> *mut c_char {
    match catch_unwind(AssertUnwindSafe(|| {
        LAST_ERROR.with(|slot| slot.borrow().clone().into_raw())
    })) {
        Ok(p) => p,
        Err(_) => CString::new("panic while reading last error")
            .unwrap()
            .into_raw(),
    }
}

/// Frees a string returned by this API. Passing null is a no-op.
#[no_mangle]
pub extern "C" fn pixel_core_string_free(ptr_: *mut c_char) {
    if ptr_.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        drop(CString::from_raw(ptr_));
    }));
}

/// Creates a core handle. Returns null on invalid arguments/internal error.
#[no_mangle]
pub extern "C" fn pixel_core_create(
    data_dir: *const c_char,
    audio_dir: *const c_char,
    art_dir: *const c_char,
    cache_max_bytes: u64,
    api_base: *const c_char,
    art_proxy: *const c_char,
) -> *mut PixelCoreHandle {
    match catch_unwind(AssertUnwindSafe(|| {
        let data_dir = match cstr_to_string(data_dir, "data_dir") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return ptr::null_mut();
            }
        };
        let audio_dir = match cstr_to_string(audio_dir, "audio_dir") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return ptr::null_mut();
            }
        };
        let art_dir = match cstr_to_string(art_dir, "art_dir") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return ptr::null_mut();
            }
        };
        let api_base = match cstr_to_string(api_base, "api_base") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return ptr::null_mut();
            }
        };
        let art_proxy = match cstr_to_string(art_proxy, "art_proxy") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return ptr::null_mut();
            }
        };
        clear_last_error();
        Box::into_raw(Box::new(PixelCoreHandle {
            inner: core::Core::new(
                data_dir,
                audio_dir,
                art_dir,
                cache_max_bytes,
                &api_base,
                &art_proxy,
            ),
        }))
    })) {
        Ok(p) => p,
        Err(_) => {
            set_last_error("panic caught at FFI boundary");
            ptr::null_mut()
        }
    }
}

/// Destroys a core handle. Passing null is a no-op.
#[no_mangle]
pub extern "C" fn pixel_core_destroy(handle: *mut PixelCoreHandle) {
    if handle.is_null() {
        return;
    }
    let _ = catch_unwind(AssertUnwindSafe(|| unsafe {
        drop(Box::from_raw(handle));
    }));
}

fn with_handle(handle: *mut PixelCoreHandle, f: impl FnOnce(&core::Core) -> i32) -> i32 {
    guard(|| {
        if handle.is_null() {
            set_last_error("handle is null");
            return PIXEL_CORE_ERR_INVALID_ARGUMENT;
        }
        // SAFETY: handle is non-null and owned by caller until destroy.
        let h = unsafe { &*handle };
        f(&h.inner)
    })
}

/// Scans text for a SoundCloud client_id. `out_id` is set to a newly allocated
/// string on success or null when not found.
#[no_mangle]
pub extern "C" fn pixel_core_scan_client_id(
    text: *const c_char,
    out_id: *mut *mut c_char,
) -> i32 {
    guard(|| {
        if out_id.is_null() {
            set_last_error("out_id is null");
            return PIXEL_CORE_ERR_INVALID_ARGUMENT;
        }
        // SAFETY: out_id is valid for write.
        unsafe { *out_id = ptr::null_mut() };
        let text = match cstr_to_string(text, "text") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return PIXEL_CORE_ERR_INVALID_ARGUMENT;
            }
        };
        match core::scan_client_id(&text) {
            Some(id) => {
                clear_last_error();
                write_out_string(out_id, id)
            }
            None => {
                clear_last_error();
                PIXEL_CORE_ERR_NOT_FOUND
            }
        }
    })
}

#[no_mangle]
pub extern "C" fn pixel_core_search_json(
    handle: *mut PixelCoreHandle,
    query: *const c_char,
    out_json: *mut *mut c_char,
) -> i32 {
    with_handle(handle, |core| {
        if out_json.is_null() {
            set_last_error("out_json is null");
            return PIXEL_CORE_ERR_INVALID_ARGUMENT;
        }
        unsafe { *out_json = ptr::null_mut() };
        let query = match cstr_to_string(query, "query") {
            Ok(v) => v,
            Err(e) => {
                set_last_error(e);
                return PIXEL_CORE_ERR_INVALID_ARGUMENT;
            }
        };
        match core.search(&query) {
            Ok(json) => {
                clear_last_error();
                write_out_string(out_json, json)
            }
            Err(e) => {
                set_last_error(e);
                PIXEL_CORE_ERR_INTERNAL
            }
        }
    })
}

#[no_mangle]
pub extern "C" fn pixel_core_resolve(
    handle: *mut PixelCoreHandle,
    track_id: i64,
    out_url: *mut *mut c_char,
    out_kind: *mut *mut c_char,
    out_mime: *mut *mut c_char,
) -> i32 {
    with_handle(handle, |core| {
        for (name, p) in [
            ("out_url", out_url),
            ("out_kind", out_kind),
            ("out_mime", out_mime),
        ] {
            if p.is_null() {
                set_last_error(format!("{name} is null"));
                return PIXEL_CORE_ERR_INVALID_ARGUMENT;
            }
            unsafe { *p = ptr::null_mut() };
        }
        match core.resolve(track_id) {
            Ok((url, kind, mime)) => {
                clear_last_error();
                let u = write_out_string(out_url, url);
                if u != PIXEL_CORE_OK {
                    return u;
                }
                let k = write_out_string(out_kind, kind);
                if k != PIXEL_CORE_OK {
                    unsafe { pixel_core_string_free(*out_url); *out_url = ptr::null_mut(); }
                    return k;
                }
                let m = write_out_string(out_mime, mime);
                if m != PIXEL_CORE_OK {
                    unsafe {
                        pixel_core_string_free(*out_url);
                        pixel_core_string_free(*out_kind);
                        *out_url = ptr::null_mut();
                        *out_kind = ptr::null_mut();
                    }
                    return m;
                }
                PIXEL_CORE_OK
            }
            Err(e) => {
                set_last_error(e);
                PIXEL_CORE_ERR_INTERNAL
            }
        }
    })
}

#[no_mangle]
pub extern "C" fn pixel_core_cached_path(
    handle: *mut PixelCoreHandle,
    track_id: i64,
    out_path: *mut *mut c_char,
) -> i32 {
    with_handle(handle, |core| {
        if out_path.is_null() {
            set_last_error("out_path is null");
            return PIXEL_CORE_ERR_INVALID_ARGUMENT;
        }
        unsafe { *out_path = ptr::null_mut() };
        match core.cached_path(track_id) {
            Some(path) => {
                clear_last_error();
                write_out_string(out_path, path)
            }
            None => {
                clear_last_error();
                PIXEL_CORE_ERR_NOT_FOUND
            }
        }
    })
}

#[no_mangle]
pub extern "C" fn pixel_core_artwork_path(
    handle: *mut PixelCoreHandle,
    track_id: i64,
    out_path: *mut *mut c_char,
) -> i32 {
    with_handle(handle, |core| {
        if out_path.is_null() {
            set_last_error("out_path is null");
            return PIXEL_CORE_ERR_INVALID_ARGUMENT;
        }
        unsafe { *out_path = ptr::null_mut() };
        match core.artwork_path(track_id) {
            Some(path) => {
                clear_last_error();
                write_out_string(out_path, path)
            }
            None => {
                clear_last_error();
                PIXEL_CORE_ERR_NOT_FOUND
            }
        }
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::ffi::CString;

    #[test]
    fn create_destroy_and_last_error_contract() {
        let data = CString::new("/tmp/pixel-core-ffi").unwrap();
        let api = CString::new("http://127.0.0.1:1").unwrap();
        let proxy = CString::new("").unwrap();
        let handle = pixel_core_create(
            data.as_ptr(),
            data.as_ptr(),
            data.as_ptr(),
            1024,
            api.as_ptr(),
            proxy.as_ptr(),
        );
        assert!(!handle.is_null());
        let err = pixel_core_last_error_message();
        assert!(!err.is_null());
        pixel_core_string_free(err);
        pixel_core_destroy(handle);
    }

    #[test]
    fn scan_client_id_contract() {
        let text = CString::new("client_id: \"abc123456789012345\"").unwrap();
        let mut out: *mut c_char = ptr::null_mut();
        let code = pixel_core_scan_client_id(text.as_ptr(), &mut out);
        assert_eq!(code, PIXEL_CORE_OK);
        assert!(!out.is_null());
        let s = unsafe { CStr::from_ptr(out) }.to_string_lossy().to_string();
        assert_eq!(s, "abc123456789012345");
        pixel_core_string_free(out);

        let miss = CString::new("nope").unwrap();
        let mut out2: *mut c_char = ptr::null_mut();
        let code2 = pixel_core_scan_client_id(miss.as_ptr(), &mut out2);
        assert_eq!(code2, PIXEL_CORE_ERR_NOT_FOUND);
        assert!(out2.is_null());
    }

    #[test]
    fn null_arg_sets_error_code() {
        let mut out: *mut c_char = ptr::null_mut();
        let code = pixel_core_scan_client_id(ptr::null(), &mut out);
        assert_eq!(code, PIXEL_CORE_ERR_INVALID_ARGUMENT);
        let err = pixel_core_last_error_message();
        let msg = unsafe { CStr::from_ptr(err) }.to_string_lossy().to_string();
        assert!(msg.contains("text is null"));
        pixel_core_string_free(err);
    }
}
