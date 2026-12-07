// 所有业务逻辑放在 lib.rs，main.rs 只作为桌面端入口。
// 这样移动端可以用 #[mobile_entry_point] 复用同一个 run()。
#![cfg_attr(not(debug_assertions), windows_subsystem = "windows")]

fn main() {
    zhuanggui_tauri_lib::run()
}
