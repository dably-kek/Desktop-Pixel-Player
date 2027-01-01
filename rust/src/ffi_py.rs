use pyo3::exceptions::PyRuntimeError;
use pyo3::prelude::*;

use crate::core::{self, DEFAULT_API_BASE};

#[pyclass]
pub struct Core {
    inner: core::Core,
}

#[pymethods]
impl Core {
    #[new]
    #[pyo3(signature = (data_dir, audio_dir, art_dir, cache_max_bytes, api_base=DEFAULT_API_BASE, art_proxy="https://wsrv.nl/?url="))]
    fn new(
        data_dir: String,
        audio_dir: String,
        art_dir: String,
        cache_max_bytes: u64,
        api_base: &str,
        art_proxy: &str,
    ) -> Self {
        Self {
            inner: core::Core::new(
                data_dir,
                audio_dir,
                art_dir,
                cache_max_bytes,
                api_base,
                art_proxy,
            ),
        }
    }

    #[pyo3(signature = (force=false))]
    fn discover_client_id(&self, py: Python<'_>, force: bool) -> PyResult<Option<String>> {
        py.detach(|| self.inner.discover_client_id(force))
            .map_err(PyRuntimeError::new_err)
    }

    fn set_client_id(&self, cid: String) {
        self.inner.set_client_id(cid);
    }

    fn client_id(&self) -> Option<String> {
        self.inner.client_id()
    }

    fn search(&self, py: Python<'_>, query: String) -> PyResult<Py<PyAny>> {
        let text = py
            .detach(|| self.inner.search(&query))
            .map_err(PyRuntimeError::new_err)?;
        let json = py.import("json")?;
        Ok(json.call_method1("loads", (text,))?.unbind())
    }

    fn resolve(&self, py: Python<'_>, track_id: i64) -> PyResult<(String, String, String)> {
        py.detach(|| self.inner.resolve(track_id))
            .map_err(PyRuntimeError::new_err)
    }

    #[pyo3(signature = (track_id, progress=None))]
    fn download(
        &self,
        py: Python<'_>,
        track_id: i64,
        progress: Option<Py<PyAny>>,
    ) -> PyResult<(String, String)> {
        let cb = progress.as_ref().map(|p| {
            let p = p.clone_ref(py);
            move |done: u64, total: u64| {
                Python::attach(|py| {
                    let _ = p.call1(py, (done, total));
                });
            }
        });
        py.detach(|| self.inner.download(track_id, cb))
            .map_err(PyRuntimeError::new_err)
    }

    fn artwork(&self, py: Python<'_>, track_id: i64, url: String) -> PyResult<Option<String>> {
        Ok(py.detach(|| self.inner.artwork(track_id, &url)))
    }

    fn cached_path(&self, track_id: i64) -> Option<String> {
        self.inner.cached_path(track_id)
    }

    fn artwork_path(&self, track_id: i64) -> Option<String> {
        self.inner.artwork_path(track_id)
    }
}

#[pyfunction]
fn scan_client_id(text: &str) -> Option<String> {
    core::scan_client_id(text)
}

#[pymodule]
pub fn pixel_core(m: &Bound<'_, PyModule>) -> PyResult<()> {
    m.add_class::<Core>()?;
    m.add_function(wrap_pyfunction!(scan_client_id, m)?)?;
    Ok(())
}
