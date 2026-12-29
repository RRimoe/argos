#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

#[cfg(windows)]
mod desktop;

#[cfg(windows)]
fn main() {
    std::process::exit(desktop::run());
}

#[cfg(not(windows))]
fn main() {
    eprintln!("Per ora Argos funziona solo su Windows.");
    std::process::exit(1);
}
