use std::f32::consts::PI;
use std::sync::{Arc, Mutex};

use rustfft::num_complex::Complex;
use rustfft::{Fft, FftPlanner};

const G0_MS2: f32 = 9.80665;
const FFT_N: usize = 512;
const HALF_N: usize = FFT_N / 2;
const SPECTRUM_BARS: usize = 96;
const WAVEFORM_LEN: usize = 180;
const DT_MIN_NS: i64 = 500_000;
const DT_MAX_NS: i64 = 100_000_000;
const SR_EMA_OLD: f32 = 0.92;
const SR_EMA_NEW: f32 = 0.08;

#[derive(Debug, Clone, Copy, PartialEq, Eq, uniffi::Enum)]
pub enum ImuAxis {
    Total,
    X,
    Y,
    Z,
}

#[derive(Debug, Clone, uniffi::Record)]
pub struct ImuSnapshot {
    pub axis: ImuAxis,
    pub sample_rate_hz: f32,
    pub nyquist_hz: f32,
    pub total_g: f32,
    pub rms_g: f32,
    pub min_g: f32,
    pub peak_g: f32,
    pub max_linear_g: f32,
    pub acc_x_g: f32,
    pub acc_y_g: f32,
    pub acc_z_g: f32,
    pub peak_freq_hz: f32,
    pub peak_amp_g: f32,
    pub peak_rpm: u32,
    pub turbulence_level: String,
    pub spectrum: Vec<f32>,
    pub waveform: Vec<f32>,
    pub has_gyro: bool,
    pub gyro_roll_dps: f32,
    pub gyro_pitch_dps: f32,
    pub gyro_yaw_dps: f32,
}

struct ImuInner {
    axis: ImuAxis,
    ring: [f32; FFT_N],
    ring_idx: usize,
    ring_count: usize,
    last_ts_ns: Option<i64>,
    sample_rate_hz: f32,
    has_sample: bool,
    total_g: f32,
    acc_x_g: f32,
    acc_y_g: f32,
    acc_z_g: f32,
    min_g: f32,
    peak_g: f32,
    max_linear_g: f32,
    has_gyro: bool,
    gyro_roll_dps: f32,
    gyro_pitch_dps: f32,
    gyro_yaw_dps: f32,
    // Pre-allocated FFT resources (zero heap allocations on hot path)
    fft: Arc<dyn Fft<f32>>,
    hann: [f32; FFT_N],
    fft_buf: Vec<Complex<f32>>,
    scratch: Vec<Complex<f32>>,
    mags: [f32; HALF_N],
}

impl ImuInner {
    fn new() -> Self {
        let mut planner = FftPlanner::<f32>::new();
        let fft = planner.plan_fft_forward(FFT_N);
        let scratch_len = fft.get_inplace_scratch_len();

        let mut hann = [0.0_f32; FFT_N];
        for (i, w) in hann.iter_mut().enumerate() {
            *w = 0.5 * (1.0 - (2.0 * PI * (i as f32) / (FFT_N as f32)).cos());
        }

        Self {
            axis: ImuAxis::Total,
            ring: [0.0; FFT_N],
            ring_idx: 0,
            ring_count: 0,
            last_ts_ns: None,
            sample_rate_hz: 0.0,
            has_sample: false,
            total_g: 0.0,
            acc_x_g: 0.0,
            acc_y_g: 0.0,
            acc_z_g: 0.0,
            min_g: f32::INFINITY,
            peak_g: 0.0,
            max_linear_g: 0.0,
            has_gyro: false,
            gyro_roll_dps: 0.0,
            gyro_pitch_dps: 0.0,
            gyro_yaw_dps: 0.0,
            fft,
            hann,
            fft_buf: vec![Complex::new(0.0, 0.0); FFT_N],
            scratch: vec![Complex::new(0.0, 0.0); scratch_len],
            mags: [0.0; HALF_N],
        }
    }

    fn reset_ring_and_peaks(&mut self) {
        self.ring.fill(0.0);
        self.ring_idx = 0;
        self.ring_count = 0;
        self.has_sample = false;
        self.min_g = f32::INFINITY;
        self.peak_g = 0.0;
        self.max_linear_g = 0.0;
    }

    fn reset_all(&mut self) {
        self.reset_ring_and_peaks();
        self.last_ts_ns = None;
        self.sample_rate_hz = 0.0;
        self.total_g = 0.0;
        self.acc_x_g = 0.0;
        self.acc_y_g = 0.0;
        self.acc_z_g = 0.0;
        self.has_gyro = false;
        self.gyro_roll_dps = 0.0;
        self.gyro_pitch_dps = 0.0;
        self.gyro_yaw_dps = 0.0;
    }

    #[inline]
    fn sample_at(&self, chrono_idx: usize) -> f32 {
        if self.ring_count < FFT_N {
            self.ring[chrono_idx]
        } else {
            self.ring[(self.ring_idx + chrono_idx) % FFT_N]
        }
    }
}

#[derive(uniffi::Object)]
pub struct ImuEngine {
    inner: Mutex<ImuInner>,
}

#[uniffi::export]
impl ImuEngine {
    #[uniffi::constructor]
    pub fn new() -> Arc<Self> {
        Arc::new(Self {
            inner: Mutex::new(ImuInner::new()),
        })
    }

    pub fn set_axis(&self, axis: ImuAxis) {
        let mut inner = self.inner.lock().unwrap();
        if inner.axis != axis {
            inner.axis = axis;
            inner.reset_ring_and_peaks();
        }
    }

    pub fn reset(&self) {
        let mut inner = self.inner.lock().unwrap();
        inner.reset_all();
    }

    pub fn push_accel(&self, ax_ms2: f32, ay_ms2: f32, az_ms2: f32, timestamp_ns: i64) {
        let mut inner = self.inner.lock().unwrap();

        let ax = ax_ms2 / G0_MS2;
        let ay = ay_ms2 / G0_MS2;
        let az = az_ms2 / G0_MS2;
        let total = (ax * ax + ay * ay + az * az).sqrt();
        let linear = (total - 1.0).abs();

        inner.acc_x_g = ax;
        inner.acc_y_g = ay;
        inner.acc_z_g = az;
        inner.total_g = total;

        if !inner.has_sample {
            inner.has_sample = true;
            inner.min_g = total;
            inner.peak_g = total;
            inner.max_linear_g = linear;
        } else {
            if total < inner.min_g {
                inner.min_g = total;
            }
            if total > inner.peak_g {
                inner.peak_g = total;
            }
            if linear > inner.max_linear_g {
                inner.max_linear_g = linear;
            }
        }

        if let Some(prev_ns) = inner.last_ts_ns {
            let dt = timestamp_ns.saturating_sub(prev_ns);
            if (DT_MIN_NS..=DT_MAX_NS).contains(&dt) {
                let inst_sr = 1_000_000_000.0_f32 / (dt as f32);
                inner.sample_rate_hz = if inner.sample_rate_hz <= 0.0 {
                    inst_sr
                } else {
                    SR_EMA_OLD * inner.sample_rate_hz + SR_EMA_NEW * inst_sr
                };
            }
        }
        inner.last_ts_ns = Some(timestamp_ns);

        let val = match inner.axis {
            ImuAxis::Total => total,
            ImuAxis::X => ax,
            ImuAxis::Y => ay,
            ImuAxis::Z => az,
        };

        let idx = inner.ring_idx;
        inner.ring[idx] = val;
        inner.ring_idx = (idx + 1) % FFT_N;
        if inner.ring_count < FFT_N {
            inner.ring_count += 1;
        }
    }

    pub fn push_gyro(&self, gx_rads: f32, gy_rads: f32, gz_rads: f32) {
        let mut inner = self.inner.lock().unwrap();
        inner.has_gyro = true;
        inner.gyro_roll_dps = gx_rads.to_degrees();
        inner.gyro_pitch_dps = gy_rads.to_degrees();
        inner.gyro_yaw_dps = gz_rads.to_degrees();
    }

    pub fn snapshot(&self) -> ImuSnapshot {
        let mut inner = self.inner.lock().unwrap();
        let n = inner.ring_count;

        let mean = if n > 0 {
            let mut sum = 0.0_f64;
            for i in 0..n {
                sum += inner.sample_at(i) as f64;
            }
            (sum / (n as f64)) as f32
        } else {
            0.0
        };

        let rms_g = if n > 0 {
            let mut sum_sq = 0.0_f64;
            for i in 0..n {
                let d = (inner.sample_at(i) - mean) as f64;
                sum_sq += d * d;
            }
            (sum_sq / (n as f64)).sqrt() as f32
        } else {
            0.0
        };

        let wf_count = n.min(WAVEFORM_LEN);
        let wf_start = n - wf_count;
        let mut waveform = Vec::with_capacity(wf_count);
        for i in wf_start..n {
            waveform.push(inner.sample_at(i) - mean);
        }

        let mut spectrum = vec![0.0_f32; SPECTRUM_BARS];
        let mut peak_freq_hz = 0.0_f32;
        let mut peak_amp_g = 0.0_f32;
        let mut peak_rpm = 0_u32;

        if n == FFT_N && inner.sample_rate_hz > 10.0 {
            for i in 0..FFT_N {
                let centered = inner.sample_at(i) - mean;
                let windowed = centered * inner.hann[i];
                inner.fft_buf[i] = Complex::new(windowed, 0.0);
            }

            let sample_rate_hz = inner.sample_rate_hz;
            let fft = Arc::clone(&inner.fft);
            let ImuInner {
                ref mut fft_buf,
                ref mut scratch,
                ref mut mags,
                ..
            } = *inner;
            fft.process_with_scratch(fft_buf, scratch);

            let scale = 4.0_f32 / (FFT_N as f32);
            mags[0] = 0.0;
            for k in 1..HALF_N {
                mags[k] = fft_buf[k].norm() * scale;
            }

            let mut best_k = 2_usize;
            let mut best_mag = mags[2];
            for k in 3..HALF_N {
                if mags[k] > best_mag {
                    best_mag = mags[k];
                    best_k = k;
                }
            }

            peak_amp_g = best_mag;
            peak_freq_hz = (best_k as f32) * sample_rate_hz / (FFT_N as f32);
            peak_rpm = (peak_freq_hz * 60.0).round().max(0.0) as u32;

            let useful_bins = HALF_N - 1; // bins 1..HALF_N
            for (b, bar) in spectrum.iter_mut().enumerate() {
                let start = 1 + (b * useful_bins) / SPECTRUM_BARS;
                let end = (1 + ((b + 1) * useful_bins) / SPECTRUM_BARS)
                    .max(start + 1)
                    .min(HALF_N);
                let mut m = 0.0_f32;
                for &val in &mags[start..end] {
                    if val > m {
                        m = val;
                    }
                }
                *bar = m;
            }
        }

        let turbulence_level = if rms_g >= 0.25 {
            "Forte"
        } else if rms_g >= 0.10 {
            "Moderata"
        } else if rms_g >= 0.03 {
            "Leggera"
        } else {
            "Calmo"
        }
        .to_string();

        ImuSnapshot {
            axis: inner.axis,
            sample_rate_hz: inner.sample_rate_hz,
            nyquist_hz: inner.sample_rate_hz * 0.5,
            total_g: inner.total_g,
            rms_g,
            min_g: if inner.has_sample { inner.min_g } else { 0.0 },
            peak_g: inner.peak_g,
            max_linear_g: inner.max_linear_g,
            acc_x_g: inner.acc_x_g,
            acc_y_g: inner.acc_y_g,
            acc_z_g: inner.acc_z_g,
            peak_freq_hz,
            peak_amp_g,
            peak_rpm,
            turbulence_level,
            spectrum,
            waveform,
            has_gyro: inner.has_gyro,
            gyro_roll_dps: inner.gyro_roll_dps,
            gyro_pitch_dps: inner.gyro_pitch_dps,
            gyro_yaw_dps: inner.gyro_yaw_dps,
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn detects_50hz_sine_at_200hz_sample_rate() {
        let engine = ImuEngine::new();
        let sr = 200.0_f32;
        let freq = 50.0_f32;
        let amp_g = 0.20_f32;
        let dt_ns = 5_000_000_i64; // 200 Hz

        for i in 0..FFT_N {
            let t = (i as f32) / sr;
            let z_g = 1.0 + amp_g * (2.0 * PI * freq * t).sin();
            engine.push_accel(0.0, 0.0, z_g * G0_MS2, (i as i64) * dt_ns);
        }

        let snap = engine.snapshot();
        assert!((snap.sample_rate_hz - 200.0).abs() < 0.1);
        assert!((snap.nyquist_hz - 100.0).abs() < 0.1);
        assert!(
            (snap.peak_freq_hz - 50.0).abs() < 0.5,
            "expected ~50 Hz, got {}",
            snap.peak_freq_hz
        );
        assert!(
            (snap.peak_amp_g - amp_g).abs() < 0.01,
            "expected amp ~{}, got {}",
            amp_g,
            snap.peak_amp_g
        );
        let expected_rms = amp_g / 2.0_f32.sqrt();
        assert!(
            (snap.rms_g - expected_rms).abs() < 0.005,
            "expected rms ~{}, got {}",
            expected_rms,
            snap.rms_g
        );
        assert_eq!(snap.peak_rpm, 3000);
        assert_eq!(snap.turbulence_level, "Moderata");
        assert_eq!(snap.spectrum.len(), SPECTRUM_BARS);
        assert_eq!(snap.waveform.len(), WAVEFORM_LEN);
    }

    #[test]
    fn axis_switch_and_gyro_conversion() {
        let engine = ImuEngine::new();
        engine.push_accel(G0_MS2 * 2.0, 0.0, 0.0, 1_000_000);
        engine.push_gyro(PI, -PI / 2.0, 0.0);

        let snap1 = engine.snapshot();
        assert!((snap1.peak_g - 2.0).abs() < 1e-4);
        assert!(snap1.has_gyro);
        assert!((snap1.gyro_roll_dps - 180.0).abs() < 1e-3);
        assert!((snap1.gyro_pitch_dps + 90.0).abs() < 1e-3);

        engine.set_axis(ImuAxis::X);
        let snap2 = engine.snapshot();
        assert_eq!(snap2.axis, ImuAxis::X);
        assert_eq!(snap2.waveform.len(), 0);
        assert_eq!(snap2.peak_g, 0.0);
    }
}
