use serde::{Deserialize, Serialize};
use std::env;
use std::fs;
use std::path::{Path, PathBuf};
use std::process::Command;
use tauri::Manager;

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ContainerInput {
    length: i32,
    width: i32,
    height: i32,
}

#[derive(Debug, Deserialize)]
#[serde(rename_all = "camelCase")]
struct CargoInput {
    code: String,
    length: i32,
    width: i32,
    height: i32,
    qty: i32,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PackingPlacement {
    no: usize,
    cargo_code: String,
    x: i32,
    y: i32,
    z: i32,
    length: i32,
    width: i32,
    height: i32,
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PackingResult {
    container_code: String,
    container_length: i32,
    container_width: i32,
    container_height: i32,
    utilization_percent: f64,
    placements: Vec<PackingPlacement>,
    source_path: String,
}

fn field_index(headers: &[&str], name: &str) -> Result<usize, String> {
    headers
        .iter()
        .position(|h| h.eq_ignore_ascii_case(name))
        .ok_or_else(|| format!("CSV 缺少列: {}", name))
}

fn read_i32(row: &[&str], index: usize, field: &str, line_no: usize) -> Result<i32, String> {
    row.get(index)
        .ok_or_else(|| format!("第 {} 行缺少列 {}", line_no, field))?
        .parse::<i32>()
        .map_err(|_| format!("第 {} 行的 {} 不是整数: {}", line_no, field, row[index]))
}

fn parse_result_csv(content: &str, source: &Path) -> Result<PackingResult, String> {
    let mut lines = content.lines().filter(|line| !line.trim().is_empty());
    let header = lines.next().ok_or_else(|| "CSV 为空".to_string())?;
    let headers: Vec<&str> = header
        .split(',')
        .map(|h| h.trim().trim_start_matches('\u{feff}'))
        .collect();

    let idx = [
        field_index(&headers, "No")?,
        field_index(&headers, "ContainerCode")?,
        field_index(&headers, "ContainerLength")?,
        field_index(&headers, "ContainerWidth")?,
        field_index(&headers, "ContainerHeight")?,
        field_index(&headers, "UtilizationPercent")?,
        field_index(&headers, "CargoCode")?,
        field_index(&headers, "X")?,
        field_index(&headers, "Y")?,
        field_index(&headers, "Z")?,
        field_index(&headers, "Length")?,
        field_index(&headers, "Width")?,
        field_index(&headers, "Height")?,
    ];

    let mut result: Option<PackingResult> = None;

    for (offset, line) in lines.enumerate() {
        let line_no = offset + 2;
        let row: Vec<&str> = line.split(',').map(|value| value.trim()).collect();
        if row.len() < headers.len() {
            return Err(format!("第 {} 行列数不足：期望 {}，实际 {}", line_no, headers.len(), row.len()));
        }

        let placement = PackingPlacement {
            no: row[idx[0]]
                .parse::<usize>()
                .map_err(|_| format!("第 {} 行的 No 不是正整数: {}", line_no, row[idx[0]]))?,
            cargo_code: row[idx[6]].to_string(),
            x: read_i32(&row, idx[7], "X", line_no)?,
            y: read_i32(&row, idx[8], "Y", line_no)?,
            z: read_i32(&row, idx[9], "Z", line_no)?,
            length: read_i32(&row, idx[10], "Length", line_no)?,
            width: read_i32(&row, idx[11], "Width", line_no)?,
            height: read_i32(&row, idx[12], "Height", line_no)?,
        };

        match result.as_mut() {
            Some(existing) => existing.placements.push(placement),
            None => {
                result = Some(PackingResult {
                    container_code: row[idx[1]].to_string(),
                    container_length: read_i32(&row, idx[2], "ContainerLength", line_no)?,
                    container_width: read_i32(&row, idx[3], "ContainerWidth", line_no)?,
                    container_height: read_i32(&row, idx[4], "ContainerHeight", line_no)?,
                    utilization_percent: row[idx[5]]
                        .parse::<f64>()
                        .map_err(|_| format!("第 {} 行的 UtilizationPercent 不是数字", line_no))?,
                    placements: vec![placement],
                    source_path: source.to_string_lossy().into_owned(),
                });
            }
        }
    }

    result.ok_or_else(|| "CSV 没有数据行".to_string())
}

/// 从当前目录逐级向上找 3dbinpacking/3dbinpacking/out/result.csv，
/// 这样无论从 tauri-app 还是工作区根目录启动都能定位到。
fn find_result_csv() -> Option<PathBuf> {
    if let Ok(value) = env::var("ZHUANGGUI_RESULT_CSV") {
        let path = PathBuf::from(value);
        if path.is_file() {
            return Some(path);
        }
    }

    let mut dir = env::current_dir().ok()?;
    loop {
        let candidate = dir.join("3dbinpacking").join("3dbinpacking").join("out").join("result.csv");
        if candidate.is_file() {
            return Some(candidate);
        }
        if !dir.pop() {
            return None;
        }
    }
}

#[tauri::command]
fn load_packing_result(path: Option<String>) -> Result<PackingResult, String> {
    let path = match path {
        Some(value) => PathBuf::from(value),
        None => find_result_csv()
            .ok_or_else(|| "找不到 result.csv，可设置环境变量 ZHUANGGUI_RESULT_CSV 指定路径".to_string())?,
    };

    let content = fs::read_to_string(&path)
        .map_err(|error| format!("读取 {} 失败: {}", path.display(), error))?;
    parse_result_csv(&content, &path)
}

#[derive(Debug, Serialize)]
#[serde(rename_all = "camelCase")]
struct PackingRunResult {
    result_path: String,
    removed_path: Option<String>,
    stdout: String,
    stderr: String,
}

/// 定位装箱工具启动器：开发期在项目目录，打包后在 resource_dir。
fn find_packing_launcher(app: &tauri::AppHandle) -> Result<PathBuf, String> {
    // Windows 用随项目的 bat（转调自带 jar），其余平台沿用 mac 的 jlink 启动器。
    let relative = if cfg!(windows) {
        Path::new("3dbinpacking-windows-x64").join("bin").join("3dbinpacking.bat")
    } else {
        Path::new("3dbinpacking-macos-arm64").join("bin").join("3dbinpacking")
    };

    if let Ok(resources) = app.path().resource_dir() {
        let candidate = resources.join(&relative);
        if candidate.is_file() {
            return Ok(candidate);
        }
    }

    let dev = Path::new(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .ok_or_else(|| "无法定位项目根目录".to_string())?
        .join(&relative);
    if dev.is_file() {
        return Ok(dev);
    }

    Err(format!("找不到装箱工具启动器：{}", dev.display()))
}

/// 选择输入目录后运行装箱 jar，产出写到输入目录同级的 output/result.csv。
#[tauri::command]
fn run_packing(input_dir: String, app: tauri::AppHandle) -> Result<PackingRunResult, String> {
    let input_dir = PathBuf::from(&input_dir);
    if !input_dir.is_dir() {
        return Err(format!("输入目录不存在：{}", input_dir.display()));
    }
    for required in ["Container.csv", "CargoOrder.csv"] {
        let file = input_dir.join(required);
        if !file.is_file() {
            return Err(format!("输入目录缺少 {}：{}", required, file.display()));
        }
    }

    let launcher = find_packing_launcher(&app)?;
    let output_dir = input_dir
        .parent()
        .ok_or_else(|| "输入目录没有上级目录，无法确定 output 位置".to_string())?
        .join("output");
    fs::create_dir_all(&output_dir)
        .map_err(|e| format!("创建输出目录 {} 失败：{}", output_dir.display(), e))?;

    let result_path = output_dir.join("result.csv");
    let removed_path = output_dir.join("packing-removed.csv");
    let _ = fs::remove_file(&result_path);
    let _ = fs::remove_file(&removed_path);

    let mut command = Command::new(&launcher);
    command
        .arg("--input").arg(&input_dir)
        .arg("--output").arg(&result_path);

    let output = command
        .output()
        .map_err(|e| format!("启动装箱程序失败：{}", e))?;

    let stdout = String::from_utf8_lossy(&output.stdout).into_owned();
    let stderr = String::from_utf8_lossy(&output.stderr).into_owned();

    match output.status.code() {
        Some(0) => {}
        Some(2) => return Err(format!("装箱失败：所有型号都放不下任何货物。\n{}", stdout)),
        code => {
            return Err(format!(
                "装箱失败（退出码 {:?}）：{}\n{}",
                code, stderr, stdout
            ))
        }
    }

    if !result_path.is_file() {
        return Err(format!("装箱程序未产出结果文件：{}", result_path.display()));
    }

    Ok(PackingRunResult {
        result_path: result_path.to_string_lossy().into_owned(),
        removed_path: if removed_path.is_file() {
            Some(removed_path.to_string_lossy().into_owned())
        } else {
            None
        },
        stdout,
        stderr,
    })
}

/// 工作台直接装箱：把前端编辑的容器/货物写成 CSV，调用同一个启动器，返回结构化结果。
#[tauri::command]
fn pack_from_data(
    container: ContainerInput,
    cargo: Vec<CargoInput>,
    app: tauri::AppHandle,
) -> Result<PackingResult, String> {
    let root = Path::new(env!("CARGO_MANIFEST_DIR"))
        .parent()
        .ok_or_else(|| "无法定位项目根目录".to_string())?;
    let input_dir = root.join(".pack-work").join("input");
    fs::create_dir_all(&input_dir)
        .map_err(|e| format!("创建工作目录失败：{}", e))?;

    let mut container_csv = String::from("Code,Length,Width,Height\n");
    container_csv.push_str(&format!(
        "C1,{},{},{}\n", container.length, container.width, container.height
    ));
    fs::write(input_dir.join("Container.csv"), container_csv)
        .map_err(|e| format!("写入 Container.csv 失败：{}", e))?;

    let mut cargo_csv = String::from("Code,Length,Width,Height,Count\n");
    for item in cargo.iter().filter(|c| c.qty > 0) {
        cargo_csv.push_str(&format!(
            "{},{},{},{},{}\n",
            item.code, item.length, item.width, item.height, item.qty
        ));
    }
    fs::write(input_dir.join("CargoOrder.csv"), cargo_csv)
        .map_err(|e| format!("写入 CargoOrder.csv 失败：{}", e))?;

    let output_dir = root.join(".pack-work").join("output");
    fs::create_dir_all(&output_dir)
        .map_err(|e| format!("创建输出目录失败：{}", e))?;
    let result_path = output_dir.join("result.csv");
    let _ = fs::remove_file(&result_path);

    let launcher = find_packing_launcher(&app)?;
    let mut command = Command::new(&launcher);
    command
        .arg("--input").arg(&input_dir)
        .arg("--output").arg(&result_path);
    let output = command
        .output()
        .map_err(|e| format!("启动装箱程序失败：{}", e))?;

    if output.status.code() != Some(0) {
        let stderr = String::from_utf8_lossy(&output.stderr);
        let stdout = String::from_utf8_lossy(&output.stdout);
        return Err(format!("装箱失败：{}\n{}", stderr, stdout));
    }
    if !result_path.is_file() {
        return Err("装箱程序未产出结果文件".to_string());
    }
    let content = fs::read_to_string(&result_path)
        .map_err(|e| format!("读取结果失败：{}", e))?;
    parse_result_csv(&content, &result_path)
}

#[tauri::command]
fn greet(name: &str) -> String {
    format!("你好，{name}！这是来自 Rust 的问候。")
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![greet, load_packing_result, run_packing, pack_from_data])
        .run(tauri::generate_context!())
        .expect("error while running tauri application");
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_real_result_csv() {
        let content = "No,ContainerCode,ContainerLength,ContainerWidth,ContainerHeight,UtilizationPercent,CargoCode,X,Y,Z,Length,Width,Height\n1,CC2,1219,244,259,76.46,CO5,0,0,0,150,120,100\n2,CC2,1219,244,259,76.46,CO5,0,120,0,150,120,100\n";
        let result = parse_result_csv(content, Path::new("result.csv")).unwrap();
        assert_eq!(result.container_code, "CC2");
        assert_eq!(result.placements.len(), 2);
        assert_eq!(result.placements[1].y, 120);
        assert_eq!(result.placements[1].height, 100);
    }

    #[test]
    fn parses_example_result_csv() {
        let path = Path::new(env!("CARGO_MANIFEST_DIR"))
            .parent()
            .unwrap()
            .join("outexample/result.csv");
        let content = fs::read_to_string(&path).unwrap();
        let result = parse_result_csv(&content, &path).unwrap();
        assert_eq!(result.container_code, "CC2");
        assert_eq!(result.placements.len(), 96);
    }
}
