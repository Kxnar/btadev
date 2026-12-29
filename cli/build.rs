fn main() {
    // Unoptimized clap parsing exceeds MSVC's 1 MiB main-thread stack.
    // Reserve the same stack size as a typical Linux shell for the debug CLI.
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() == Ok("windows")
        && std::env::var("CARGO_CFG_TARGET_ENV").as_deref() == Ok("msvc")
        && std::env::var("PROFILE").as_deref() == Ok("debug")
    {
        println!("cargo:rustc-link-arg-bin=btadev=/STACK:8388608");
    }
}
