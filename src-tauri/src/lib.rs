use serde::Serialize;
use std::env;
use std::fs;
use std::path::{Path, PathBuf};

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

#[tauri::command]
fn greet(name: &str) -> String {
    format!("你好，{name}！这是来自 Rust 的问候。")
}

#[cfg_attr(mobile, tauri::mobile_entry_point)]
pub fn run() {
    tauri::Builder::default()
        .plugin(tauri_plugin_dialog::init())
        .invoke_handler(tauri::generate_handler![greet, load_packing_result])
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
    fn finds_and_parses_workspace_result_csv() {
        let path = find_result_csv().expect("result.csv should be found from the workspace");
        let content = fs::read_to_string(&path).unwrap();
        let result = parse_result_csv(&content, &path).unwrap();
        assert_eq!(result.container_code, "CC2");
        assert_eq!(result.placements.len(), 96);
    }
}
