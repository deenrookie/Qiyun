//! Select at startup. The old router/full flags still pin a deployment.
use super::*;
use std::sync::OnceLock;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
enum Mode {
    Lite,
    Standard,
    Performance,
}
#[derive(Debug)]
pub struct Policy {
    mode: Mode,
    auto: bool,
    pub slots: usize,
    hdd: Option<bool>,
}
static POLICY: OnceLock<Policy> = OnceLock::new();

fn decide(request: &str, cpu: usize, mib: u64, hdd: Option<bool>) -> Result<Policy> {
    let auto = request == "auto";
    let mode = match request {
        "lite" | "router" => Mode::Lite,
        "full" | "standard" => Mode::Standard,
        "performance" => Mode::Performance,
        "auto" if mib < 1024 || cpu < 2 => Mode::Lite,
        "auto" if mib >= 8192 && cpu >= 6 && hdd != Some(true) => Mode::Performance,
        "auto" => Mode::Standard,
        _ => bail!("QIYUN_PROFILE: auto / lite / standard / performance / router / full"),
    };
    let target = match mode {
        Mode::Lite => 1,
        Mode::Standard => 2,
        Mode::Performance => 8,
    };
    let limit = if hdd == Some(true) { 2 } else { cpu };
    Ok(Policy {
        mode,
        auto,
        slots: target.min(limit).min(cpu).min((mib / 512) as usize).max(1),
        hdd,
    })
}

#[cfg(target_os = "linux")]
fn resources(mut cpu: usize) -> (usize, u64, Option<bool>) {
    use std::os::unix::fs::MetadataExt;
    let read = |p: &str| fs::read_to_string(p).unwrap_or_default();
    let mut ram = read("/proc/meminfo")
        .lines()
        .find(|l| l.starts_with("MemTotal:"))
        .and_then(|l| l.split_whitespace().nth(1)?.parse::<u64>().ok())
        .unwrap_or(2048 * 1024)
        / 1024;
    for p in [
        "/sys/fs/cgroup/memory.max",
        "/sys/fs/cgroup/memory/memory.limit_in_bytes",
    ] {
        if let Ok(n) = read(p).trim().parse::<u64>() {
            ram = ram.min(n >> 20);
        }
    }
    let quota = read("/sys/fs/cgroup/cpu.max");
    let legacy = format!(
        "{} {}",
        read("/sys/fs/cgroup/cpu/cpu.cfs_quota_us"),
        read("/sys/fs/cgroup/cpu/cpu.cfs_period_us")
    );
    for s in [quota, legacy] {
        let mut it = s.split_whitespace().map(str::parse::<usize>);
        if let (Some(Ok(q)), Some(Ok(p))) = (it.next(), it.next())
            && p > 0
        {
            cpu = cpu.min((q / p).max(1));
        }
    }
    let disk = || -> Option<bool> {
        let base = PathBuf::from(env::var_os("QIYUN_DATA").unwrap_or_else(|| "data".into()));
        let base = std::path::absolute(base).ok()?;
        let dev = base.ancestors().find_map(|p| fs::metadata(p).ok())?.dev();
        let dir = fs::canonicalize(format!(
            "/sys/dev/block/{}:{}",
            libc::major(dev),
            libc::minor(dev)
        ))
        .ok()?;
        dir.ancestors().take(2).find_map(|d| {
            match fs::read_to_string(d.join("queue/rotational")).ok()?.trim() {
                "0" => Some(false),
                "1" => Some(true),
                _ => None,
            }
        })
    };
    (cpu, ram, disk())
}
#[cfg(windows)]
fn resources(cpu: usize) -> (usize, u64, Option<bool>) {
    #[repr(C)]
    struct Status {
        len: u32,
        load: u32,
        total: u64,
        rest: [u64; 6],
    }
    unsafe extern "system" {
        fn GlobalMemoryStatusEx(status: *mut Status) -> i32;
    }
    let mut m = Status {
        len: std::mem::size_of::<Status>() as u32,
        load: 0,
        total: 0,
        rest: [0; 6],
    };
    // SAFETY: writable MEMORYSTATUSEX with dwLength initialized, valid for this call.
    let ok = unsafe { GlobalMemoryStatusEx(&mut m) };
    (cpu, if ok != 0 { m.total >> 20 } else { 2048 }, None)
}
#[cfg(target_os = "macos")]
fn resources(cpu: usize) -> (usize, u64, Option<bool>) {
    let mut bytes = 0u64;
    let mut len = std::mem::size_of::<u64>();
    // SAFETY: sysctl writes at most len bytes into a live u64, no new value supplied.
    let ok = unsafe {
        libc::sysctlbyname(
            c"hw.memsize".as_ptr(),
            (&mut bytes as *mut u64).cast(),
            &mut len,
            std::ptr::null_mut(),
            0,
        )
    };
    (cpu, if ok == 0 { bytes >> 20 } else { 2048 }, None)
}
#[cfg(not(any(windows, target_os = "linux", target_os = "macos")))]
fn resources(cpu: usize) -> (usize, u64, Option<bool>) {
    (cpu, 2048, None)
}

pub fn init() -> Result<bool> {
    let (cpu, mib, detected) = resources(
        std::thread::available_parallelism()
            .map(usize::from)
            .unwrap_or(1),
    );
    let hdd = match env::var("QIYUN_DISK").as_deref() {
        Ok("hdd") => Some(true),
        Ok("ssd") => Some(false),
        Ok("auto") | Err(_) => detected,
        _ => bail!("QIYUN_DISK: auto / hdd / ssd"),
    };
    let p = decide(
        &env::var("QIYUN_PROFILE").unwrap_or_else(|_| "auto".into()),
        cpu,
        mib,
        hdd,
    )?;
    let lite = p.mode == Mode::Lite;
    POLICY.set(p).unwrap();
    Ok(lite)
}
pub fn policy() -> &'static Policy {
    POLICY.get_or_init(|| decide("standard", 2, 2048, None).unwrap())
}
impl Policy {
    pub fn fast(&self) -> bool {
        self.mode == Mode::Performance
    }
    pub fn capabilities(&self) -> Value {
        let media = derivative::capabilities();
        json!({"v":1,"mode":match self.mode{Mode::Lite=>"lite", Mode::Standard=>"standard", Mode::Performance=>"performance"},
            "auto":self.auto,"workers":self.slots,"rotational":self.hdd,
            "side":if router_mode(){320}else{420},"client":router_mode(),
            "video":media["video"]!=true,"special":media["photo"]!=true,
            "preview":!router_mode()})
    }
}
#[cfg(test)]
mod tests {
    use super::*;
    #[test]
    fn selection() {
        for (cpu, mib, hdd, mode, n) in [
            (1, 192, None, Mode::Lite, 1),
            (8, 512, None, Mode::Lite, 1),
            (4, 2048, None, Mode::Standard, 2),
            (8, 16384, Some(true), Mode::Standard, 2),
            (12, 16384, Some(false), Mode::Performance, 8),
        ] {
            let p = decide("auto", cpu, mib, hdd).unwrap();
            assert_eq!((p.mode, p.slots), (mode, n));
        }
        assert_eq!(decide("performance", 2, 512, None).unwrap().slots, 1);
        assert!(decide("unknown", 4, 4096, None).is_err());
    }
}
