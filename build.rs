use std::{env, fs, path::PathBuf, process::Command};

fn main() {
    println!("cargo:rerun-if-changed=web/favicon.ico");
    println!("cargo:rerun-if-changed=brand/qiyun.rc");
    if env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows")
        || env::var("CARGO_CFG_TARGET_ENV").as_deref() != Ok("msvc")
    {
        return;
    }
    // In a developer shell rc.exe is on PATH. Also support plain cargo builds.
    let sdk = env::var_os("ProgramFiles(x86)")
        .map(PathBuf::from)
        .and_then(|root| fs::read_dir(root.join("Windows Kits/10/bin")).ok())
        .into_iter()
        .flatten()
        .flatten()
        .map(|dir| dir.path().join("x64/rc.exe"))
        .filter(|rc| rc.is_file())
        .max();
    let output = PathBuf::from(env::var_os("OUT_DIR").unwrap()).join("qiyun.res");
    let result = Command::new(sdk.unwrap_or_else(|| "rc.exe".into()))
        .args(["/nologo", "/fo"])
        .arg(&output)
        .arg("brand/qiyun.rc")
        .status()
        .expect("Windows SDK resource compiler rc.exe");
    assert!(result.success(), "could not embed the Qiyun icon");
    println!("cargo:rustc-link-arg-bin=qiyun={}", output.display());
}
