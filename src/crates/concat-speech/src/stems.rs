// SPDX-License-Identifier: AGPL-3.0-or-later
// SPDX-FileCopyrightText: 2026 Jareer Abdullah

//! Shared WAV stem writer and chunk seam assembly for voice & vocal separation.

use std::collections::HashMap;
use std::io::{Seek, SeekFrom, Write};
use std::path::{Path, PathBuf};

/// The two files a recording is split into.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Stems {
    /// The isolated voice/vocals: 16-bit PCM WAV, matching the recording's channels.
    pub voice: PathBuf,
    /// Everything else (instrumental/background), in the same format.
    pub rest: PathBuf,
}

/// Where a separation run has got to, for a progress bar: `0.0..=1.0`.
pub type Progress<'a> = &'a mut (dyn FnMut(f32) + Send);

pub(crate) fn part(path: &Path) -> PathBuf {
    let mut name = path.as_os_str().to_owned();
    name.push(".part");
    PathBuf::from(name)
}

/// The stems' channels: one for a mono source, two for any other.
pub(crate) fn channels_of(source: &Path, stream: Option<usize>) -> Result<usize, String> {
    let info = concat_media::probe::probe(source).map_err(|error| error.to_string())?;
    let audio = info
        .audio_streams
        .iter()
        .find(|audio| stream.is_none_or(|index| audio.index as usize == index))
        .or(info.audio.as_ref())
        .ok_or("the clip's file has no sound to separate")?;
    Ok(if audio.channels == 1 { 1 } else { 2 })
}

/// A stretch of a stem: its first sample and its samples, interleaved in
/// the recording's channels.
pub(crate) struct Piece {
    pub(crate) at: usize,
    pub(crate) voice: Vec<f32>,
    /// The recording over the same stretch.
    pub(crate) original: Vec<f32>,
}

/// What a chunk answers: the stretch it alone covers, and the two seams
/// it shares with its neighbours.
pub(crate) struct ChunkOut {
    pub(crate) index: usize,
    pub(crate) body: Piece,
    /// The seam with the chunk before, which is seam `index`.
    pub(crate) head: Option<Piece>,
    /// The seam with the chunk after, seam `index + 1`.
    pub(crate) tail: Option<Piece>,
}

/// The two stems, and the seams waiting for their second half.
pub(crate) struct Writer {
    pub(crate) voice: Wav,
    pub(crate) rest: Wav,
    pub(crate) seams: HashMap<usize, Piece>,
}

impl Writer {
    fn put(&mut self, piece: &Piece) -> Result<(), String> {
        let rest: Vec<f32> = piece
            .original
            .iter()
            .zip(&piece.voice)
            .map(|(original, voice)| original - voice)
            .collect();
        self.voice.write_at(piece.at, &piece.voice)?;
        self.rest.write_at(piece.at, &rest)
    }

    fn meet(&mut self, seam: usize, piece: Piece) -> Result<(), String> {
        match self.seams.remove(&seam) {
            Some(other) => {
                if other.at != piece.at || other.voice.len() != piece.voice.len() {
                    return Err("voice isolation: a seam's halves do not line up".to_owned());
                }
                let voice = other
                    .voice
                    .iter()
                    .zip(&piece.voice)
                    .map(|(a, b)| a + b)
                    .collect();
                self.put(&Piece {
                    at: piece.at,
                    voice,
                    original: piece.original,
                })
            }
            None => {
                self.seams.insert(seam, piece);
                Ok(())
            }
        }
    }

    pub(crate) fn take(&mut self, out: ChunkOut) -> Result<(), String> {
        self.put(&out.body)?;
        if let Some(head) = out.head {
            self.meet(out.index, head)?;
        }
        if let Some(tail) = out.tail {
            self.meet(out.index + 1, tail)?;
        }
        Ok(())
    }
}

/// A 16-bit PCM WAV of known length, written in pieces in any order.
pub(crate) struct Wav {
    file: std::fs::File,
    path: PathBuf,
    channels: usize,
}

impl Wav {
    pub(crate) fn create(
        path: &Path,
        rate: u32,
        channels: usize,
        samples: usize,
    ) -> Result<Wav, String> {
        let fail = |error: std::io::Error| format!("could not write {}: {error}", path.display());
        let mut file = std::fs::File::create(path).map_err(fail)?;
        let data = (samples * channels * 2) as u32;
        let block = (channels * 2) as u16;
        let mut header = Vec::with_capacity(44);
        header.extend_from_slice(b"RIFF");
        header.extend_from_slice(&(36 + data).to_le_bytes());
        header.extend_from_slice(b"WAVEfmt ");
        header.extend_from_slice(&16u32.to_le_bytes());
        header.extend_from_slice(&1u16.to_le_bytes());
        header.extend_from_slice(&(channels as u16).to_le_bytes());
        header.extend_from_slice(&rate.to_le_bytes());
        header.extend_from_slice(&(rate * u32::from(block)).to_le_bytes());
        header.extend_from_slice(&block.to_le_bytes());
        header.extend_from_slice(&16u16.to_le_bytes());
        header.extend_from_slice(b"data");
        header.extend_from_slice(&data.to_le_bytes());
        file.write_all(&header).map_err(fail)?;
        file.set_len(44 + u64::from(data)).map_err(fail)?;
        Ok(Wav {
            file,
            path: path.to_path_buf(),
            channels,
        })
    }

    pub(crate) fn write_at(&mut self, at: usize, interleaved: &[f32]) -> Result<(), String> {
        let fail =
            |error: std::io::Error| format!("could not write {}: {error}", self.path.display());
        let bytes: Vec<u8> = interleaved
            .iter()
            .flat_map(|sample| ((sample.clamp(-1.0, 1.0) * 32767.0).round() as i16).to_le_bytes())
            .collect();
        self.file
            .seek(SeekFrom::Start(44 + (at * self.channels * 2) as u64))
            .map_err(fail)?;
        self.file.write_all(&bytes).map_err(fail)
    }

    pub(crate) fn finish(self) -> Result<(), String> {
        self.file
            .sync_all()
            .map_err(|error| format!("could not write {}: {error}", self.path.display()))
    }
}
