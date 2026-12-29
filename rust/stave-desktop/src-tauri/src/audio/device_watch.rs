use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::Arc;

#[cfg(target_os = "windows")]
mod win_impl {
    use super::*;
    use std::sync::mpsc;
    use std::thread::JoinHandle;
    use windows::core::{implement, Result as WinResult, PCWSTR};
    use windows::Win32::Foundation::PROPERTYKEY;
    use windows::Win32::Media::Audio::{
        eConsole, eMultimedia, eRender, EDataFlow, ERole, IMMDeviceEnumerator,
        IMMNotificationClient, IMMNotificationClient_Impl, MMDeviceEnumerator, DEVICE_STATE,
    };
    use windows::Win32::System::Com::{
        CoCreateInstance, CoInitializeEx, CoUninitialize, CLSCTX_ALL, COINIT_MULTITHREADED,
    };

    #[implement(IMMNotificationClient)]
    struct DeviceChangeClient {
        epoch: Arc<AtomicU64>,
    }

    impl IMMNotificationClient_Impl for DeviceChangeClient_Impl {
        fn OnDeviceStateChanged(
            &self,
            _pwstrdeviceid: &PCWSTR,
            _dwnewstate: DEVICE_STATE,
        ) -> WinResult<()> {
            Ok(())
        }

        fn OnDeviceAdded(&self, _pwstrdeviceid: &PCWSTR) -> WinResult<()> {
            Ok(())
        }

        fn OnDeviceRemoved(&self, _pwstrdeviceid: &PCWSTR) -> WinResult<()> {
            Ok(())
        }

        fn OnDefaultDeviceChanged(
            &self,
            flow: EDataFlow,
            role: ERole,
            _pwstrdefaultdeviceid: &PCWSTR,
        ) -> WinResult<()> {
            if flow == eRender && (role == eConsole || role == eMultimedia) {
                self.epoch.fetch_add(1, Ordering::SeqCst);
            }
            Ok(())
        }

        fn OnPropertyValueChanged(
            &self,
            _pwstrdeviceid: &PCWSTR,
            _key: &PROPERTYKEY,
        ) -> WinResult<()> {
            Ok(())
        }
    }

    pub struct DeviceWatcher {
        pub epoch: Arc<AtomicU64>,
        stop: Arc<AtomicBool>,
        stop_tx: Option<mpsc::Sender<()>>,
        thread: Option<JoinHandle<()>>,
    }

    impl DeviceWatcher {
        pub fn start() -> Self {
            let epoch = Arc::new(AtomicU64::new(0));
            let stop = Arc::new(AtomicBool::new(false));
            let (stop_tx, stop_rx) = mpsc::channel();
            let epoch_bg = Arc::clone(&epoch);
            let thread = std::thread::Builder::new()
                .name("stave-audio-devwatch".to_string())
                .spawn(move || unsafe {
                    let hr = CoInitializeEx(None, COINIT_MULTITHREADED);
                    let need_uninit = hr.is_ok();
                    if let Ok(enumerator) = CoCreateInstance::<_, IMMDeviceEnumerator>(
                        &MMDeviceEnumerator,
                        None,
                        CLSCTX_ALL,
                    ) {
                        let client: IMMNotificationClient =
                            DeviceChangeClient { epoch: epoch_bg }.into();
                        if enumerator
                            .RegisterEndpointNotificationCallback(&client)
                            .is_ok()
                        {
                            let _ = stop_rx.recv();
                            let _ = enumerator.UnregisterEndpointNotificationCallback(&client);
                        }
                    }
                    if need_uninit {
                        CoUninitialize();
                    }
                })
                .ok();
            Self {
                epoch,
                stop,
                stop_tx: Some(stop_tx),
                thread,
            }
        }

        pub fn epoch(&self) -> u64 {
            self.epoch.load(Ordering::Acquire)
        }
    }

    impl Drop for DeviceWatcher {
        fn drop(&mut self) {
            self.stop.store(true, Ordering::SeqCst);
            if let Some(tx) = self.stop_tx.take() {
                let _ = tx.send(());
            }
            if let Some(t) = self.thread.take() {
                let _ = t.join();
            }
        }
    }
}

#[cfg(target_os = "windows")]
pub use win_impl::DeviceWatcher;

#[cfg(not(target_os = "windows"))]
pub struct DeviceWatcher {
    epoch: Arc<AtomicU64>,
}

#[cfg(not(target_os = "windows"))]
impl DeviceWatcher {
    pub fn start() -> Self {
        Self {
            epoch: Arc::new(AtomicU64::new(0)),
        }
    }

    pub fn epoch(&self) -> u64 {
        self.epoch.load(Ordering::Acquire)
    }
}
