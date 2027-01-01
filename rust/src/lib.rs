//! pixel_core crate boundaries.
//!
//! - `core`: pure domain logic (no PyO3, C-ABI-friendly types)
//! - `ffi_py`: thin PyO3 adapter preserving the Python contract
//! - `ffi_c`: C ABI surface for Kotlin/JNI/JNA (feature `ffi_c`)

pub mod core;

#[cfg(feature = "ffi_py")]
mod ffi_py;

#[cfg(feature = "ffi_c")]
pub mod ffi_c;

#[cfg(feature = "ffi_py")]
pub use ffi_py::pixel_core;
