// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah and Concat contributors

//! Portable native `.cuncat` project bundle export and import.
//!
//! A `.cuncat` file is a standard ZIP archive containing:
//! - `project.json`: the complete Concat project document (timeline, clips,
//!   effects, transitions, text, masks, audio, keyframes, Color Studio grading)
//!   with every media, font, `.cube` LUT, and Color Match reference image path
//!   rewritten to a portable relative path (`media/<unique_file>`).
//! - `media/`: streaming copies of every referenced file.
//!
//! All file I/O streams through a fixed 64 KiB buffer so large 4K video files
//! never spike RAM on mobile devices.

use std::collections::HashMap;
use std::fs::{self, File};
use std::io::{BufReader, BufWriter, Read, Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::projects::{self, ProjectInfo};
use crate::session;

/// Fixed streaming copy buffer (64 KiB) to keep mobile memory usage flat.
const STREAM_BUF: usize = 64 * 1024;

/// Maximum entry / archive size for classic 32-bit ZIP headers (4 GiB - 1).
const ZIP32_LIMIT: u64 = u32::MAX as u64;

/// Relative subdirectory where Android pre-stages `content://` URIs before export.
const URI_CACHE_REL: &str = "media/.bundle_uri_cache";

/// Summary returned after exporting a `.cuncat` portable project bundle.
#[cfg_attr(feature = "schema", derive(schemars::JsonSchema))]
#[derive(Clone, PartialEq, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BundleReport {
    /// Destination `.cuncat` archive path written on disk.
    pub output: String,
    /// Number of media/asset files bundled inside `media/`.
    pub files: usize,
    /// Total size of the written `.cuncat` archive in bytes.
    pub bytes: u64,
    /// Paths that were missing or unreadable during export (with error reason).
    pub missing: Vec<String>,
}

/// Exports the project folder at `project_dir` into a self-contained portable
/// `.cuncat` ZIP archive at `output_path`.
///
/// Packs the full timeline document (`project.concat`, stored inside the ZIP as
/// `project.json` with every media/font/LUT/reference path rewritten to
/// `media/<unique_file>`), the project manifest (`concat.json`), thumbnails, and
/// streaming 64 KiB copies of all referenced media files.
pub fn export_bundle(project_dir: &Path, output_path: &Path) -> Result<BundleReport, String> {
    let manifest_file = projects::manifest_path(project_dir);
    if !manifest_file.is_file() {
        return Err(format!(
            "no project manifest found in {}",
            project_dir.display()
        ));
    }
    let manifest_text = fs::read_to_string(&manifest_file)
        .map_err(|error| format!("could not read {}: {error}", manifest_file.display()))?;
    let manifest_val: Value = serde_json::from_str(&manifest_text)
        .map_err(|error| format!("project manifest is not valid JSON: {error}"))?;

    // Read the actual full timeline document (`project.concat`), falling back to
    // `project.concat.prev` or legacy embedded manifest JSON if not yet migrated.
    let doc_path = session::document_path(project_dir);
    let prev_path = project_dir.join(format!("{}.prev", session::DOCUMENT));
    let mut doc: Value = if doc_path.is_file() {
        let raw = fs::read_to_string(&doc_path)
            .map_err(|error| format!("could not read {}: {error}", doc_path.display()))?;
        serde_json::from_str(&raw)
            .map_err(|error| format!("{} is not valid JSON: {error}", doc_path.display()))?
    } else if prev_path.is_file() {
        eprintln!(
            "[cuncat-bundle] {} not found; falling back to {}",
            doc_path.display(),
            prev_path.display()
        );
        let raw = fs::read_to_string(&prev_path)
            .map_err(|error| format!("could not read {}: {error}", prev_path.display()))?;
        serde_json::from_str(&raw)
            .map_err(|error| format!("{} is not valid JSON: {error}", prev_path.display()))?
    } else {
        eprintln!(
            "[cuncat-bundle] warning: {} not found in {}; exporting manifest only",
            session::DOCUMENT,
            project_dir.display()
        );
        manifest_val.clone()
    };

    let mut seen: HashMap<String, String> = HashMap::new();
    let mut entries: Vec<(String, PathBuf)> = Vec::new();
    let mut missing: Vec<String> = Vec::new();
    let mut next_index: usize = 1;

    rewrite_paths_for_export(
        &mut doc,
        project_dir,
        &mut seen,
        &mut entries,
        &mut missing,
        &mut next_index,
    );

    if let Some(parent) = output_path.parent()
        && !parent.as_os_str().is_empty()
    {
        fs::create_dir_all(parent)
            .map_err(|error| format!("could not create {}: {error}", parent.display()))?;
    }

    let project_bytes = serde_json::to_vec(&doc)
        .map_err(|error| format!("could not serialize project.json: {error}"))?;
    let manifest_bytes = serde_json::to_vec_pretty(&manifest_val)
        .map_err(|error| format!("could not serialize concat.json: {error}"))?;
    let project_name = manifest_val
        .get("name")
        .and_then(Value::as_str)
        .or_else(|| doc.get("name").and_then(Value::as_str))
        .unwrap_or("Concat Project")
        .to_owned();
    let meta_bytes = serde_json::to_vec_pretty(&serde_json::json!({
        "format": "cuncat-bundle",
        "version": 2,
        "name": project_name,
        "mediaCount": entries.len(),
        "missingCount": missing.len(),
    }))
    .map_err(|error| format!("could not serialize bundle metadata: {error}"))?;

    let file = File::create(output_path)
        .map_err(|error| format!("could not create {}: {error}", output_path.display()))?;
    let mut zip = ZipStreamWriter::new(file);

    zip.write_bytes("project.json", &project_bytes)?;
    zip.write_bytes("concat.json", &manifest_bytes)?;
    zip.write_bytes("cuncat-bundle.json", &meta_bytes)?;

    // Preserve cover thumbnail and card metadata if present in the project folder.
    for extra_name in [
        "cover.jpg",
        "cover.png",
        "cover.webp",
        ".concat-thumb.png",
        ".concat-card.json",
        "caption_tracks.json",
    ] {
        let extra_path = project_dir.join(extra_name);
        if extra_path.is_file()
            && let Err(error) = zip.stream_file(extra_name, &extra_path)
        {
            eprintln!(
                "[cuncat-bundle] warning: skipped optional asset {}: {error}",
                extra_path.display()
            );
        }
    }

    let mut bundled_count = 0usize;
    for (zip_rel, src_path) in &entries {
        match zip.stream_file(zip_rel, src_path) {
            Ok(()) => bundled_count += 1,
            Err(error) => {
                eprintln!(
                    "[cuncat-bundle] error streaming media {} -> {zip_rel}: {error}",
                    src_path.display()
                );
                return Err(format!(
                    "failed to package media {}: {error}",
                    src_path.display()
                ));
            }
        }
    }

    let total_bytes = zip.finish()?;
    if !missing.is_empty() {
        eprintln!(
            "[cuncat-bundle] exported {} ({bundled_count} media, {total_bytes}B), missing {}: {:?}",
            output_path.display(),
            missing.len(),
            missing
        );
    }
    Ok(BundleReport {
        output: output_path.to_string_lossy().into_owned(),
        files: bundled_count,
        bytes: total_bytes,
        missing,
    })
}

/// Imports a portable `.cuncat` archive into a fresh project folder inside
/// `projects_parent_dir`, rewriting every bundled `media/...` path back to a
/// valid local absolute path and registering the project in recents.
pub fn import_bundle(
    bundle_path: &Path,
    projects_parent_dir: &Path,
    config_dir: &Path,
) -> Result<ProjectInfo, String> {
    if !bundle_path.is_file() {
        return Err(format!("bundle file not found: {}", bundle_path.display()));
    }
    let mut reader = ZipStreamReader::open(bundle_path)?;

    // Read full timeline document (`project.json` or `project.concat`).
    let doc_entry = if reader.has_entry("project.json") {
        "project.json"
    } else if reader.has_entry(session::DOCUMENT) {
        session::DOCUMENT
    } else if reader.has_entry("concat.json") {
        "concat.json"
    } else {
        return Err("invalid .cuncat archive: missing project.json".to_owned());
    };

    let doc_bytes = reader.read_entry_bytes(doc_entry, 64 * 1024 * 1024)?;
    let mut doc: Value = serde_json::from_slice(&doc_bytes)
        .map_err(|error| format!("project.json inside bundle is invalid: {error}"))?;

    // Read optional manifest (`concat.json`) and bundle metadata (`cuncat-bundle.json`).
    let manifest_opt: Option<Value> =
        if doc_entry != "concat.json" && reader.has_entry("concat.json") {
            let bytes = reader.read_entry_bytes("concat.json", 4 * 1024 * 1024)?;
            serde_json::from_slice(&bytes).ok()
        } else {
            None
        };
    let meta_opt: Option<Value> = if reader.has_entry("cuncat-bundle.json") {
        reader
            .read_entry_bytes("cuncat-bundle.json", 1024 * 1024)
            .ok()
            .and_then(|bytes| serde_json::from_slice(&bytes).ok())
    } else {
        None
    };

    let fallback_name = bundle_path
        .file_stem()
        .and_then(|s| s.to_str())
        .unwrap_or("Imported Project");
    let raw_name = manifest_opt
        .as_ref()
        .and_then(|m| m.get("name").and_then(Value::as_str))
        .or_else(|| {
            meta_opt
                .as_ref()
                .and_then(|m| m.get("name").and_then(Value::as_str))
        })
        .or_else(|| doc.get("name").and_then(Value::as_str))
        .filter(|s| !s.trim().is_empty())
        .unwrap_or(fallback_name)
        .to_owned();

    fs::create_dir_all(projects_parent_dir).map_err(|error| {
        format!(
            "could not create projects folder {}: {error}",
            projects_parent_dir.display()
        )
    })?;

    let dest_dir = unique_project_dir(projects_parent_dir, &raw_name);
    fs::create_dir_all(&dest_dir)
        .map_err(|error| format!("could not create {}: {error}", dest_dir.display()))?;

    // Stream all media/, thumbnail, and cover files out of the archive cleanly.
    let entry_names: Vec<String> = reader.entry_names();
    for name in entry_names {
        if name == "project.json"
            || name == session::DOCUMENT
            || name == "concat.json"
            || name == "cuncat-bundle.json"
        {
            continue;
        }
        let safe_rel = sanitize_relative_path(&name)?;
        if safe_rel.as_os_str().is_empty() {
            continue;
        }
        let target = dest_dir.join(&safe_rel);
        reader.extract_entry_to_file(&name, &target)?;
    }

    // Rewrite every portable `media/...` path back to local absolute paths.
    rewrite_paths_for_import(&mut doc, &dest_dir);

    let is_concat_doc = doc.get(concat_doc::file::MARKER).is_some();
    if is_concat_doc {
        let project_concat = session::document_path(&dest_dir);
        let doc_out = serde_json::to_vec(&doc)
            .map_err(|error| format!("could not serialize imported project.concat: {error}"))?;
        fs::write(&project_concat, &doc_out)
            .map_err(|error| format!("could not write {}: {error}", project_concat.display()))?;

        // Write concat.json manifest so projects::open & recents match on Windows & Android.
        let manifest_val = manifest_opt.unwrap_or_else(|| synthesize_manifest(&doc, &raw_name));
        let manifest_out = serde_json::to_string_pretty(&manifest_val)
            .map_err(|error| format!("could not serialize imported concat.json: {error}"))?;
        let concat_json = dest_dir.join("concat.json");
        fs::write(&concat_json, manifest_out)
            .map_err(|error| format!("could not write {}: {error}", concat_json.display()))?;
    } else {
        // Legacy or manifest-only v1 bundle fallback.
        let concat_json = dest_dir.join("concat.json");
        let out_text = serde_json::to_string_pretty(&doc)
            .map_err(|error| format!("could not serialize imported project: {error}"))?;
        fs::write(&concat_json, out_text)
            .map_err(|error| format!("could not write {}: {error}", concat_json.display()))?;
    }

    let dest_str = dest_dir.to_string_lossy().into_owned();
    let info = projects::open(&dest_str)?;
    let _ = projects::remember(config_dir, &info);
    Ok(info)
}

fn synthesize_manifest(doc: &Value, name: &str) -> Value {
    let mut width = 1080u64;
    let mut height = 1920u64;
    let mut rate_num = 30i64;
    let mut rate_den = 1i64;

    if let Some(seqs) = doc.get("sequences").and_then(Value::as_object) {
        let showing = doc
            .get("view")
            .and_then(|v| v.get("showing"))
            .and_then(Value::as_str);
        let chosen = showing
            .and_then(|id| seqs.get(id))
            .or_else(|| seqs.values().next());
        if let Some(frame) = chosen.and_then(|s| s.get("frame")) {
            if let Some(w) = frame.get("width").and_then(Value::as_u64) {
                width = w.max(16);
            }
            if let Some(h) = frame.get("height").and_then(Value::as_u64) {
                height = h.max(16);
            }
            if let Some(rate) = frame.get("rate") {
                if let Some(n) = rate.get("num").and_then(Value::as_i64) {
                    rate_num = n.max(1);
                }
                if let Some(d) = rate.get("den").and_then(Value::as_i64) {
                    rate_den = d.max(1);
                }
            }
        }
    }

    serde_json::json!({
        "concat": env!("CARGO_PKG_VERSION"),
        "name": name,
        "video": {
            "width": width,
            "height": height,
            "rateNum": rate_num,
            "rateDen": rate_den,
        }
    })
}

fn unique_project_dir(parent: &Path, name: &str) -> PathBuf {
    let base = projects::folder_name(name);
    let candidate = parent.join(&base);
    if !candidate.exists() {
        return candidate;
    }
    for n in 2..10_000 {
        let numbered = parent.join(format!("{base}-{n}"));
        if !numbered.exists() {
            return numbered;
        }
    }
    parent.join(format!("{base}-imported"))
}

fn safe_file_component(path: &Path) -> String {
    let raw = path
        .file_name()
        .and_then(|s| s.to_str())
        .unwrap_or("asset.bin");
    let clean: String = raw
        .chars()
        .map(|c| {
            if c.is_ascii_alphanumeric() || c == '.' || c == '-' || c == '_' {
                c
            } else {
                '_'
            }
        })
        .collect();
    if clean.is_empty() || clean == "." || clean == ".." {
        "asset.bin".to_owned()
    } else {
        clean
    }
}

fn sanitize_relative_path(name: &str) -> Result<PathBuf, String> {
    if name.contains('\0') || name.contains('\\') || name.starts_with('/') {
        return Err(format!("unsafe path inside .cuncat archive: {name}"));
    }
    let mut out = PathBuf::new();
    for part in name.split('/') {
        if part.is_empty() || part == "." {
            continue;
        }
        if part == ".." || part.contains(':') {
            return Err(format!("unsafe path traversal in .cuncat archive: {name}"));
        }
        out.push(part);
    }
    Ok(out)
}

/// Deterministic 64-bit FNV-1a hex digest used to match Android `ContentResolver`
/// pre-staged files for `content://` URIs.
fn fnv1a_hex(text: &str) -> String {
    let mut hash: u64 = 0xcbf2_9ce4_8422_2325;
    for &b in text.as_bytes() {
        hash ^= u64::from(b);
        hash = hash.wrapping_mul(0x0000_0100_0000_01b3);
    }
    format!("{hash:016x}")
}

fn decode_percent(input: &str) -> String {
    let bytes = input.as_bytes();
    let mut out = Vec::with_capacity(bytes.len());
    let mut i = 0;
    while i < bytes.len() {
        if bytes[i] == b'%'
            && i + 2 < bytes.len()
            && let (Some(hi), Some(lo)) = (hex_nibble(bytes[i + 1]), hex_nibble(bytes[i + 2]))
        {
            out.push((hi << 4) | lo);
            i += 3;
            continue;
        }
        out.push(bytes[i]);
        i += 1;
    }
    String::from_utf8(out).unwrap_or_else(|_| input.to_owned())
}

fn hex_nibble(b: u8) -> Option<u8> {
    match b {
        b'0'..=b'9' => Some(b - b'0'),
        b'a'..=b'f' => Some(b - b'a' + 10),
        b'A'..=b'F' => Some(b - b'A' + 10),
        _ => None,
    }
}

/// Resolves a media path (absolute, relative to `project_dir`, `file://` URI,
/// Android `content://` pre-staged cache, or project-local folder fallback) to
/// a readable file path on disk.
fn resolve_source_path(raw: &str, project_dir: &Path) -> Result<PathBuf, String> {
    let trimmed = raw.trim();
    if trimmed.is_empty() {
        return Err("empty path".to_owned());
    }

    // 1. Android `content://` URI pre-staged into `<project_dir>/media/.bundle_uri_cache/`
    if trimmed.starts_with("content://") {
        let prefix = fnv1a_hex(trimmed);
        let cache_dir = project_dir.join(URI_CACHE_REL);
        if let Ok(entries) = fs::read_dir(&cache_dir) {
            for entry in entries.flatten() {
                let name = entry.file_name();
                if let Some(s) = name.to_str()
                    && (s == prefix || s.starts_with(&format!("{prefix}.")))
                {
                    let candidate = entry.path();
                    if File::open(&candidate).is_ok() {
                        return Ok(candidate);
                    }
                }
            }
        }
        return Err("Android content:// URI could not be staged for file reading".to_owned());
    }

    // 2. Strip `file://` URI scheme if present
    let normalized = if let Some(rest) = trimmed.strip_prefix("file://") {
        let decoded = decode_percent(rest);
        // Handle Windows `file:///C:/...` -> `C:/...`
        let bytes = decoded.as_bytes();
        if bytes.len() >= 3 && bytes[0] == b'/' && bytes[2] == b':' {
            decoded[1..].to_owned()
        } else {
            decoded
        }
    } else {
        trimmed.to_owned()
    };

    let direct = PathBuf::from(&normalized);
    let primary = if direct.is_absolute() {
        direct.clone()
    } else {
        project_dir.join(&direct)
    };
    if primary.is_file() {
        File::open(&primary).map_err(|error| format!("unreadable ({error})"))?;
        return Ok(primary);
    }

    // 2b. Normalize Windows backslashes if moving projects across OSes.
    if normalized.contains('\\') {
        let slashed = normalized.replace('\\', "/");
        let alt = PathBuf::from(&slashed);
        let alt_path = if alt.is_absolute() {
            alt
        } else {
            project_dir.join(&alt)
        };
        if alt_path.is_file() && File::open(&alt_path).is_ok() {
            return Ok(alt_path);
        }
    }

    // 3. Project-local fallback (handles media moved inside project folder)
    if let Some(file_name) = direct.file_name() {
        for subdir in [
            "media",
            "media/stock",
            "media/color",
            "media/stems",
            "audio",
            "assets",
            "cache",
        ] {
            let candidate = project_dir.join(subdir).join(file_name);
            if candidate.is_file() && File::open(&candidate).is_ok() {
                return Ok(candidate);
            }
        }
    }

    Err(format!("file not found at {}", primary.display()))
}

fn register_asset(
    raw: &str,
    project_dir: &Path,
    seen: &mut HashMap<String, String>,
    entries: &mut Vec<(String, PathBuf)>,
    missing: &mut Vec<String>,
    next_index: &mut usize,
) -> Option<String> {
    if raw.trim().is_empty() {
        return None;
    }
    let resolved = match resolve_source_path(raw, project_dir) {
        Ok(path) => path,
        Err(reason) => {
            eprintln!("[cuncat-bundle] skipping unreadable media '{raw}': {reason}");
            missing.push(format!("{raw} ({reason})"));
            return None;
        }
    };
    let key = fs::canonicalize(&resolved)
        .unwrap_or_else(|_| resolved.clone())
        .to_string_lossy()
        .into_owned();
    if let Some(existing) = seen.get(&key) {
        return Some(existing.clone());
    }
    let rel = format!("media/{:04}_{}", *next_index, safe_file_component(&resolved));
    *next_index += 1;
    seen.insert(key, rel.clone());
    entries.push((rel.clone(), resolved));
    Some(rel)
}

/// Walks the project JSON and rewrites every external file path (media bin,
/// custom fonts, `.cube` LUTs, Color Match reference images) to `media/...`.
fn rewrite_paths_for_export(
    doc: &mut Value,
    project_dir: &Path,
    seen: &mut HashMap<String, String>,
    entries: &mut Vec<(String, PathBuf)>,
    missing: &mut Vec<String>,
    next_index: &mut usize,
) {
    // 1. Media bin table (`media`: object map or array of media entries with `.path`)
    if let Some(media) = doc.get_mut("media") {
        rewrite_table_paths(media, project_dir, seen, entries, missing, next_index);
    }
    // 2. Project custom fonts table (`fonts`: entries with `.path`)
    if let Some(fonts) = doc.get_mut("fonts") {
        rewrite_table_paths(fonts, project_dir, seen, entries, missing, next_index);
    }
    // 3. Nested LUT paths & Color Match reference image paths anywhere in the document
    rewrite_named_fields_export(doc, project_dir, seen, entries, missing, next_index);
}

fn rewrite_table_paths(
    table: &mut Value,
    project_dir: &Path,
    seen: &mut HashMap<String, String>,
    entries: &mut Vec<(String, PathBuf)>,
    missing: &mut Vec<String>,
    next_index: &mut usize,
) {
    let mut handle_entry = |entry: &mut Value| {
        if let Some(path_val) = entry.get_mut("path")
            && let Some(raw) = path_val.as_str().map(str::to_owned)
            && !raw.is_empty()
            && let Some(rel) =
                register_asset(&raw, project_dir, seen, entries, missing, next_index)
        {
            *path_val = Value::String(rel);
        }
    };
    match table {
        Value::Object(map) => {
            for entry in map.values_mut() {
                handle_entry(entry);
            }
        }
        Value::Array(list) => {
            for entry in list {
                handle_entry(entry);
            }
        }
        _ => {}
    }
}

fn rewrite_named_fields_export(
    node: &mut Value,
    project_dir: &Path,
    seen: &mut HashMap<String, String>,
    entries: &mut Vec<(String, PathBuf)>,
    missing: &mut Vec<String>,
    next_index: &mut usize,
) {
    match node {
        Value::Object(map) => {
            for (k, v) in map.iter_mut() {
                if matches!(
                    k.as_str(),
                    "lutPath" | "refImagePath" | "lut_path" | "ref_image_path"
                ) && let Some(raw) = v.as_str().map(str::to_owned)
                    && !raw.is_empty()
                    && let Some(rel) =
                        register_asset(&raw, project_dir, seen, entries, missing, next_index)
                {
                    *v = Value::String(rel);
                } else {
                    rewrite_named_fields_export(v, project_dir, seen, entries, missing, next_index);
                }
            }
        }
        Value::Array(list) => {
            for item in list {
                rewrite_named_fields_export(item, project_dir, seen, entries, missing, next_index);
            }
        }
        _ => {}
    }
}

/// Rewrites every relative `media/...` path inside the imported JSON back to
/// the destination device's local absolute path under `dest_dir`.
fn rewrite_paths_for_import(doc: &mut Value, dest_dir: &Path) {
    let resolve_rel = |raw: &str| -> Option<String> {
        let rel = raw.strip_prefix("media/")?;
        let safe = sanitize_relative_path(&format!("media/{rel}")).ok()?;
        Some(dest_dir.join(safe).to_string_lossy().into_owned())
    };
    fn walk(node: &mut Value, resolve_rel: &dyn Fn(&str) -> Option<String>) {
        match node {
            Value::Object(map) => {
                for (k, v) in map.iter_mut() {
                    if matches!(
                        k.as_str(),
                        "path" | "lutPath" | "refImagePath" | "lut_path" | "ref_image_path"
                    ) && let Some(raw) = v.as_str()
                        && let Some(abs) = resolve_rel(raw)
                    {
                        *v = Value::String(abs);
                    } else {
                        walk(v, resolve_rel);
                    }
                }
            }
            Value::Array(list) => {
                for item in list {
                    walk(item, resolve_rel);
                }
            }
            _ => {}
        }
    }
    walk(doc, &resolve_rel);
}

// ── Streaming Standard ZIP Writer & Reader (STORE method 0, IEEE CRC-32) ──

struct Crc32 {
    state: u32,
}

impl Crc32 {
    fn new() -> Self {
        Self { state: 0xFFFF_FFFF }
    }

    fn update(&mut self, bytes: &[u8]) {
        let mut crc = self.state;
        for &b in bytes {
            crc ^= u32::from(b);
            for _ in 0..8 {
                let mask = (crc & 1).wrapping_neg();
                crc = (crc >> 1) ^ (0xEDB8_8320 & mask);
            }
        }
        self.state = crc;
    }

    fn finish(self) -> u32 {
        !self.state
    }
}

struct CentralEntry {
    name: String,
    crc: u32,
    size: u32,
    local_offset: u32,
}

struct ZipStreamWriter {
    out: BufWriter<File>,
    entries: Vec<CentralEntry>,
    offset: u64,
}

impl ZipStreamWriter {
    fn new(file: File) -> Self {
        Self {
            out: BufWriter::with_capacity(STREAM_BUF, file),
            entries: Vec::new(),
            offset: 0,
        }
    }

    fn write_bytes(&mut self, name: &str, data: &[u8]) -> Result<(), String> {
        let mut crc = Crc32::new();
        crc.update(data);
        self.write_store_entry(name, data.len() as u64, crc.finish(), |w| {
            w.write_all(data)
                .map_err(|error| format!("zip write error: {error}"))
        })
    }

    fn stream_file(&mut self, name: &str, path: &Path) -> Result<(), String> {
        let meta = fs::metadata(path)
            .map_err(|error| format!("could not stat {}: {error}", path.display()))?;
        let file_size = meta.len();
        if file_size > ZIP32_LIMIT {
            return Err(format!(
                "file {} exceeds 4 GiB standard ZIP entry limit",
                path.display()
            ));
        }

        // First streaming pass computes exact CRC-32 with 64 KiB buffer (flat RAM).
        let mut crc = Crc32::new();
        let mut buf = vec![0u8; STREAM_BUF];
        {
            let mut r = BufReader::with_capacity(
                STREAM_BUF,
                File::open(path)
                    .map_err(|error| format!("could not open {}: {error}", path.display()))?,
            );
            loop {
                let n = r
                    .read(&mut buf)
                    .map_err(|error| format!("could not read {}: {error}", path.display()))?;
                if n == 0 {
                    break;
                }
                crc.update(&buf[..n]);
            }
        }

        let checksum = crc.finish();
        self.write_store_entry(name, file_size, checksum, |w| {
            let mut r = BufReader::with_capacity(
                STREAM_BUF,
                File::open(path)
                    .map_err(|error| format!("could not open {}: {error}", path.display()))?,
            );
            let mut written = 0u64;
            loop {
                let n = r
                    .read(&mut buf)
                    .map_err(|error| format!("could not read {}: {error}", path.display()))?;
                if n == 0 {
                    break;
                }
                w.write_all(&buf[..n])
                    .map_err(|error| format!("could not write archive: {error}"))?;
                written += n as u64;
            }
            if written != file_size {
                return Err(format!(
                    "file {} changed size while bundling",
                    path.display()
                ));
            }
            Ok(())
        })
    }

    fn write_store_entry(
        &mut self,
        name: &str,
        size: u64,
        crc: u32,
        write_payload: impl FnOnce(&mut BufWriter<File>) -> Result<(), String>,
    ) -> Result<(), String> {
        let name_bytes = name.as_bytes();
        if name_bytes.len() > u16::MAX as usize {
            return Err(format!("entry name too long: {name}"));
        }
        if self.offset > ZIP32_LIMIT || size > ZIP32_LIMIT {
            return Err("bundle archive exceeds 4 GiB limit".to_owned());
        }
        let local_offset = self.offset as u32;
        let size32 = size as u32;

        // Local File Header (30 bytes + filename)
        let mut header = [0u8; 30];
        header[0..4].copy_from_slice(&0x0403_4b50u32.to_le_bytes());
        header[4..6].copy_from_slice(&20u16.to_le_bytes()); // version needed 2.0
        header[6..8].copy_from_slice(&0x0800u16.to_le_bytes()); // UTF-8 filename flag
        header[8..10].copy_from_slice(&0u16.to_le_bytes()); // STORE (method 0)
        header[14..18].copy_from_slice(&crc.to_le_bytes());
        header[18..22].copy_from_slice(&size32.to_le_bytes());
        header[22..26].copy_from_slice(&size32.to_le_bytes());
        header[26..28].copy_from_slice(&(name_bytes.len() as u16).to_le_bytes());

        self.out
            .write_all(&header)
            .map_err(|error| format!("zip header write failed: {error}"))?;
        self.out
            .write_all(name_bytes)
            .map_err(|error| format!("zip name write failed: {error}"))?;
        write_payload(&mut self.out)?;

        self.offset += 30 + name_bytes.len() as u64 + size;
        self.entries.push(CentralEntry {
            name: name.to_owned(),
            crc,
            size: size32,
            local_offset,
        });
        Ok(())
    }

    fn finish(mut self) -> Result<u64, String> {
        if self.offset > ZIP32_LIMIT {
            return Err("bundle archive exceeds 4 GiB limit".to_owned());
        }
        if self.entries.len() > u16::MAX as usize {
            return Err("too many files in project bundle".to_owned());
        }
        let cd_offset = self.offset as u32;
        let mut cd_size: u64 = 0;

        for entry in &self.entries {
            let name_bytes = entry.name.as_bytes();
            let mut cd = [0u8; 46];
            cd[0..4].copy_from_slice(&0x0201_4b50u32.to_le_bytes());
            cd[4..6].copy_from_slice(&20u16.to_le_bytes());
            cd[6..8].copy_from_slice(&20u16.to_le_bytes());
            cd[8..10].copy_from_slice(&0x0800u16.to_le_bytes()); // UTF-8
            cd[10..12].copy_from_slice(&0u16.to_le_bytes()); // STORE
            cd[16..20].copy_from_slice(&entry.crc.to_le_bytes());
            cd[20..24].copy_from_slice(&entry.size.to_le_bytes());
            cd[24..28].copy_from_slice(&entry.size.to_le_bytes());
            cd[28..30].copy_from_slice(&(name_bytes.len() as u16).to_le_bytes());
            cd[42..46].copy_from_slice(&entry.local_offset.to_le_bytes());
            self.out
                .write_all(&cd)
                .map_err(|error| format!("zip central directory write failed: {error}"))?;
            self.out
                .write_all(name_bytes)
                .map_err(|error| format!("zip central name write failed: {error}"))?;
            cd_size += 46 + name_bytes.len() as u64;
        }

        let count = self.entries.len() as u16;
        let mut eocd = [0u8; 22];
        eocd[0..4].copy_from_slice(&0x0605_4b50u32.to_le_bytes());
        eocd[8..10].copy_from_slice(&count.to_le_bytes());
        eocd[10..12].copy_from_slice(&count.to_le_bytes());
        eocd[12..16].copy_from_slice(&(cd_size as u32).to_le_bytes());
        eocd[16..20].copy_from_slice(&cd_offset.to_le_bytes());
        self.out
            .write_all(&eocd)
            .map_err(|error| format!("zip EOCD write failed: {error}"))?;
        self.out
            .flush()
            .map_err(|error| format!("zip flush failed: {error}"))?;
        Ok(self.offset + cd_size + 22)
    }
}

struct ReadEntry {
    method: u16,
    crc: u32,
    compressed_size: u64,
    local_offset: u64,
}

struct ZipStreamReader {
    file: File,
    entries: HashMap<String, ReadEntry>,
    order: Vec<String>,
}

impl ZipStreamReader {
    fn open(path: &Path) -> Result<Self, String> {
        let mut file = File::open(path)
            .map_err(|error| format!("could not open {}: {error}", path.display()))?;
        let file_len = file
            .metadata()
            .map_err(|error| format!("could not inspect {}: {error}", path.display()))?
            .len();
        if file_len < 22 {
            return Err("file is not a valid .cuncat ZIP archive".to_owned());
        }

        // Scan up to last 66 KiB for EOCD signature `0x06054b50`.
        let tail_len = file_len.min(65_557) as usize;
        file.seek(SeekFrom::End(-(tail_len as i64)))
            .map_err(|error| format!("seek failed: {error}"))?;
        let mut tail = vec![0u8; tail_len];
        file.read_exact(&mut tail)
            .map_err(|error| format!("read EOCD failed: {error}"))?;

        let mut eocd_pos = None;
        for pos in (0..=tail_len.saturating_sub(22)).rev() {
            if tail[pos..pos + 4] == 0x0605_4b50u32.to_le_bytes() {
                eocd_pos = Some(pos);
                break;
            }
        }
        let pos = eocd_pos
            .ok_or_else(|| "invalid .cuncat archive: missing ZIP trailer".to_owned())?;
        let entry_count = u16::from_le_bytes([tail[pos + 10], tail[pos + 11]]) as usize;
        let cd_size = u32::from_le_bytes([
            tail[pos + 12],
            tail[pos + 13],
            tail[pos + 14],
            tail[pos + 15],
        ]) as usize;
        let cd_offset = u32::from_le_bytes([
            tail[pos + 16],
            tail[pos + 17],
            tail[pos + 18],
            tail[pos + 19],
        ]) as u64;

        if cd_offset + cd_size as u64 > file_len {
            return Err("corrupted .cuncat archive: central directory out of bounds".to_owned());
        }
        file.seek(SeekFrom::Start(cd_offset))
            .map_err(|error| format!("seek to central directory failed: {error}"))?;
        let mut cd = vec![0u8; cd_size];
        file.read_exact(&mut cd)
            .map_err(|error| format!("read central directory failed: {error}"))?;

        let mut entries = HashMap::with_capacity(entry_count);
        let mut order = Vec::with_capacity(entry_count);
        let mut cursor = 0usize;
        for _ in 0..entry_count {
            if cursor + 46 > cd.len() || cd[cursor..cursor + 4] != 0x0201_4b50u32.to_le_bytes() {
                return Err("corrupted .cuncat archive: invalid directory entry".to_owned());
            }
            let method = u16::from_le_bytes([cd[cursor + 10], cd[cursor + 11]]);
            let crc = u32::from_le_bytes([
                cd[cursor + 16],
                cd[cursor + 17],
                cd[cursor + 18],
                cd[cursor + 19],
            ]);
            let comp_size = u32::from_le_bytes([
                cd[cursor + 20],
                cd[cursor + 21],
                cd[cursor + 22],
                cd[cursor + 23],
            ]) as u64;
            let name_len = u16::from_le_bytes([cd[cursor + 28], cd[cursor + 29]]) as usize;
            let extra_len = u16::from_le_bytes([cd[cursor + 30], cd[cursor + 31]]) as usize;
            let comment_len = u16::from_le_bytes([cd[cursor + 32], cd[cursor + 33]]) as usize;
            let local_offset = u32::from_le_bytes([
                cd[cursor + 42],
                cd[cursor + 43],
                cd[cursor + 44],
                cd[cursor + 45],
            ]) as u64;

            let name_end = cursor + 46 + name_len;
            if name_end + extra_len + comment_len > cd.len() {
                return Err("corrupted .cuncat archive: truncated entry metadata".to_owned());
            }
            let name = String::from_utf8_lossy(&cd[cursor + 46..name_end]).into_owned();
            cursor = name_end + extra_len + comment_len;

            if !name.ends_with('/') {
                order.push(name.clone());
                entries.insert(
                    name,
                    ReadEntry {
                        method,
                        crc,
                        compressed_size: comp_size,
                        local_offset,
                    },
                );
            }
        }

        Ok(Self {
            file,
            entries,
            order,
        })
    }

    fn has_entry(&self, name: &str) -> bool {
        self.entries.contains_key(name)
    }

    fn entry_names(&self) -> Vec<String> {
        self.order.clone()
    }

    fn seek_to_data(&mut self, name: &str) -> Result<(u64, u32), String> {
        let entry = self
            .entries
            .get(name)
            .ok_or_else(|| format!("missing entry in .cuncat archive: {name}"))?;
        if entry.method != 0 {
            return Err(format!(
                "unsupported ZIP compression method {} for {name} (expected STORE)",
                entry.method
            ));
        }
        let size = entry.compressed_size;
        let crc = entry.crc;
        self.file
            .seek(SeekFrom::Start(entry.local_offset))
            .map_err(|error| format!("seek local header failed: {error}"))?;
        let mut lh = [0u8; 30];
        self.file
            .read_exact(&mut lh)
            .map_err(|error| format!("read local header failed: {error}"))?;
        if lh[0..4] != 0x0403_4b50u32.to_le_bytes() {
            return Err(format!("corrupted local header for {name}"));
        }
        let name_len = u16::from_le_bytes([lh[26], lh[27]]) as i64;
        let extra_len = u16::from_le_bytes([lh[28], lh[29]]) as i64;
        self.file
            .seek(SeekFrom::Current(name_len + extra_len))
            .map_err(|error| format!("seek entry data failed: {error}"))?;
        Ok((size, crc))
    }

    fn read_entry_bytes(&mut self, name: &str, max_bytes: usize) -> Result<Vec<u8>, String> {
        let (size, expected_crc) = self.seek_to_data(name)?;
        if size > max_bytes as u64 {
            return Err(format!("entry {name} exceeds size limit"));
        }
        let mut data = vec![0u8; size as usize];
        self.file
            .read_exact(&mut data)
            .map_err(|error| format!("failed reading {name}: {error}"))?;
        let mut crc = Crc32::new();
        crc.update(&data);
        if crc.finish() != expected_crc {
            return Err(format!("checksum mismatch for {name}"));
        }
        Ok(data)
    }

    fn extract_entry_to_file(&mut self, name: &str, dest: &Path) -> Result<(), String> {
        let (mut remaining, expected_crc) = self.seek_to_data(name)?;
        if let Some(parent) = dest.parent() {
            fs::create_dir_all(parent)
                .map_err(|error| format!("could not create {}: {error}", parent.display()))?;
        }
        let out_file = File::create(dest)
            .map_err(|error| format!("could not create {}: {error}", dest.display()))?;
        let mut writer = BufWriter::with_capacity(STREAM_BUF, out_file);
        let mut buf = vec![0u8; STREAM_BUF];
        let mut crc = Crc32::new();
        while remaining > 0 {
            let chunk = (remaining as usize).min(buf.len());
            self.file
                .read_exact(&mut buf[..chunk])
                .map_err(|error| format!("failed extracting {name}: {error}"))?;
            crc.update(&buf[..chunk]);
            writer
                .write_all(&buf[..chunk])
                .map_err(|error| format!("failed writing {}: {error}", dest.display()))?;
            remaining -= chunk as u64;
        }
        writer
            .flush()
            .map_err(|error| format!("failed flushing {}: {error}", dest.display()))?;
        if crc.finish() != expected_crc {
            let _ = fs::remove_file(dest);
            return Err(format!("corrupted file inside .cuncat bundle: {name}"));
        }
        Ok(())
    }
}
