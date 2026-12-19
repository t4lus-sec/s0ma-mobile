//! Shared binary wire protocol for `s0ma` native QUIC daemon & `s0ma-client`.
//!
//! Stream layout over ALPN `s0ma-quic/1`:
//! - **Client-initiated bidi stream (Stream 0):** high-priority control +
//!   interactive terminal stream (`Hello`/`Welcome`, keystrokes `Stdin`,
//!   `Resize` with exact `TIOCGWINSZ` pixel dims, TUI `Stdout` text,
//!   `MediaBarrier` sync markers, `Ping`/`Pong`, `Exit`).
//! - **Server-initiated uni streams (Media):** raw binary Kitty graphics
//!   payloads (`a=t` / `a=f` decoded from base64 on server -> 25% smaller over
//!   the wire -> re-encoded to Kitty base64 locally on the laptop). Separate
//!   streams eliminate TCP head-of-line blocking between browser images and
//!   keystrokes/text.
//! - **Server-initiated bidi streams (Laptop RPC):** direct native replacement
//!   for `ssh -R` reverse Unix-socket forwarding (file transfers, clipboard,
//!   `/machine client` command execution).

use serde::{Deserialize, Serialize};
use std::io;
use tokio::io::{AsyncRead, AsyncReadExt, AsyncWrite, AsyncWriteExt};

pub const ALPN: &[u8] = b"s0ma-quic/1";
pub const PROTOCOL_VERSION: u16 = 1;
pub const DEFAULT_PORT: u16 = 42420;
pub const MAX_FRAME_BYTES: usize = 16 * 1024 * 1024;

/// First byte written on every server-initiated bidirectional stream.
pub const BIDI_STREAM_LAPTOP_RPC: u8 = 0x01;

/// Control stream frame type tags (1 byte type + 4 byte big-endian length + body).
pub const TAG_HELLO: u8 = 0x01;
pub const TAG_WELCOME: u8 = 0x02;
pub const TAG_ERROR: u8 = 0x03;
pub const TAG_STDIN: u8 = 0x10;
pub const TAG_STDOUT: u8 = 0x11;
pub const TAG_RESIZE: u8 = 0x12;
pub const TAG_MEDIA_BARRIER: u8 = 0x13;
pub const TAG_PING: u8 = 0x14;
pub const TAG_PONG: u8 = 0x15;
pub const TAG_EXIT: u8 = 0x16;

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ClientHello {
    pub version: u16,
    pub cols: u16,
    pub rows: u16,
    pub xpixel: u16,
    pub ypixel: u16,
    pub term: String,
    pub colorterm: String,
    pub kitty_graphics: bool,
    pub host: String,
    pub home: String,
    pub exec_capable: bool,
}

#[derive(Clone, Debug, Serialize, Deserialize)]
pub struct ServerWelcome {
    pub version: u16,
    pub server_version: String,
    /// SHA-256 hex digest of the workstation's compiled `s0ma-client` binary
    /// (for zero-overhead automatic client self-update check on connect).
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub client_sha256: Option<String>,
}

#[derive(Clone, Debug, PartialEq, Eq)]
pub enum ControlFrame {
    Hello(ClientHello),
    Welcome(ServerWelcome),
    Error(String),
    Stdin(Vec<u8>),
    Stdout(Vec<u8>),
    Resize {
        cols: u16,
        rows: u16,
        xpixel: u16,
        ypixel: u16,
    },
    /// Synchronization barrier referencing a `MediaFrame.seq` sent on a
    /// separate uni stream (used for `a=t` base uploads before `a=p`/`U+10EEEE`
    /// so Kitty never references an image ID before its bytes arrive).
    MediaBarrier(u64),
    Ping(u64),
    Pong(u64),
    Exit(i32),
}

// Manual PartialEq/Eq for ClientHello & ServerWelcome via serde or derive:
impl PartialEq for ClientHello {
    fn eq(&self, other: &Self) -> bool {
        self.version == other.version
            && self.cols == other.cols
            && self.rows == other.rows
            && self.xpixel == other.xpixel
            && self.ypixel == other.ypixel
            && self.term == other.term
            && self.kitty_graphics == other.kitty_graphics
            && self.host == other.host
    }
}
impl Eq for ClientHello {}

impl PartialEq for ServerWelcome {
    fn eq(&self, other: &Self) -> bool {
        self.version == other.version && self.server_version == other.server_version
    }
}
impl Eq for ServerWelcome {}

/// Binary Kitty graphics payload sent on an independent server-initiated QUIC
/// unidirectional stream.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct MediaFrame {
    pub seq: u64,
    /// `true` if `Stream 0` emits a matching `MediaBarrier(seq)` waiting on
    /// this upload (e.g. `a=t` full texture upload). `false` for in-place
    /// `a=f` frame edits that can apply asynchronously as soon as received.
    pub needs_barrier: bool,
    /// Kitty APC header keys (everything between `\x1b_G` and `;`, with
    /// chunking key `m=...` stripped).
    pub header: String,
    /// Raw decoded binary payload (e.g. raw PNG bytes — 25% smaller than base64!).
    pub payload: Vec<u8>,
}

pub async fn write_control<W: AsyncWrite + Unpin>(w: &mut W, frame: &ControlFrame) -> io::Result<()> {
    let (tag, body): (u8, Vec<u8>) = match frame {
        ControlFrame::Hello(h) => (
            TAG_HELLO,
            serde_json::to_vec(h).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?,
        ),
        ControlFrame::Welcome(v) => (
            TAG_WELCOME,
            serde_json::to_vec(v).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?,
        ),
        ControlFrame::Error(msg) => (TAG_ERROR, msg.as_bytes().to_vec()),
        ControlFrame::Stdin(data) => (TAG_STDIN, data.clone()),
        ControlFrame::Stdout(data) => (TAG_STDOUT, data.clone()),
        ControlFrame::Resize {
            cols,
            rows,
            xpixel,
            ypixel,
        } => {
            let mut b = Vec::with_capacity(8);
            b.extend_from_slice(&cols.to_be_bytes());
            b.extend_from_slice(&rows.to_be_bytes());
            b.extend_from_slice(&xpixel.to_be_bytes());
            b.extend_from_slice(&ypixel.to_be_bytes());
            (TAG_RESIZE, b)
        }
        ControlFrame::MediaBarrier(seq) => (TAG_MEDIA_BARRIER, seq.to_be_bytes().to_vec()),
        ControlFrame::Ping(v) => (TAG_PING, v.to_be_bytes().to_vec()),
        ControlFrame::Pong(v) => (TAG_PONG, v.to_be_bytes().to_vec()),
        ControlFrame::Exit(code) => (TAG_EXIT, code.to_be_bytes().to_vec()),
    };
    if body.len() > MAX_FRAME_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("control frame too large ({} bytes)", body.len()),
        ));
    }
    let mut hdr = [0u8; 5];
    hdr[0] = tag;
    hdr[1..5].copy_from_slice(&(body.len() as u32).to_be_bytes());
    w.write_all(&hdr).await?;
    if !body.is_empty() {
        w.write_all(&body).await?;
    }
    Ok(())
}

pub async fn read_control<R: AsyncRead + Unpin>(r: &mut R) -> io::Result<Option<ControlFrame>> {
    let mut hdr = [0u8; 5];
    match r.read_exact(&mut hdr).await {
        Ok(_) => {}
        Err(e) if e.kind() == io::ErrorKind::UnexpectedEof => return Ok(None),
        Err(e) => return Err(e),
    }
    let tag = hdr[0];
    let len = u32::from_be_bytes([hdr[1], hdr[2], hdr[3], hdr[4]]) as usize;
    if len > MAX_FRAME_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("incoming control frame too large ({len} bytes)"),
        ));
    }
    let mut body = vec![0u8; len];
    if len > 0 {
        r.read_exact(&mut body).await?;
    }
    let frame = match tag {
        TAG_HELLO => ControlFrame::Hello(
            serde_json::from_slice(&body)
                .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?,
        ),
        TAG_WELCOME => ControlFrame::Welcome(
            serde_json::from_slice(&body)
                .map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?,
        ),
        TAG_ERROR => ControlFrame::Error(String::from_utf8_lossy(&body).into_owned()),
        TAG_STDIN => ControlFrame::Stdin(body),
        TAG_STDOUT => ControlFrame::Stdout(body),
        TAG_RESIZE => {
            if body.len() != 8 {
                return Err(io::Error::new(io::ErrorKind::InvalidData, "bad Resize frame"));
            }
            ControlFrame::Resize {
                cols: u16::from_be_bytes([body[0], body[1]]),
                rows: u16::from_be_bytes([body[2], body[3]]),
                xpixel: u16::from_be_bytes([body[4], body[5]]),
                ypixel: u16::from_be_bytes([body[6], body[7]]),
            }
        }
        TAG_MEDIA_BARRIER => {
            if body.len() != 8 {
                return Err(io::Error::new(io::ErrorKind::InvalidData, "bad MediaBarrier"));
            }
            ControlFrame::MediaBarrier(u64::from_be_bytes(body.try_into().unwrap()))
        }
        TAG_PING => {
            if body.len() != 8 {
                return Err(io::Error::new(io::ErrorKind::InvalidData, "bad Ping"));
            }
            ControlFrame::Ping(u64::from_be_bytes(body.try_into().unwrap()))
        }
        TAG_PONG => {
            if body.len() != 8 {
                return Err(io::Error::new(io::ErrorKind::InvalidData, "bad Pong"));
            }
            ControlFrame::Pong(u64::from_be_bytes(body.try_into().unwrap()))
        }
        TAG_EXIT => {
            if body.len() != 4 {
                return Err(io::Error::new(io::ErrorKind::InvalidData, "bad Exit"));
            }
            ControlFrame::Exit(i32::from_be_bytes(body.try_into().unwrap()))
        }
        other => {
            return Err(io::Error::new(
                io::ErrorKind::InvalidData,
                format!("unknown control frame tag 0x{other:02x}"),
            ));
        }
    };
    Ok(Some(frame))
}

#[allow(dead_code)]
pub async fn write_media<W: AsyncWrite + Unpin>(w: &mut W, frame: &MediaFrame) -> io::Result<()> {
    let hdr_bytes = frame.header.as_bytes();
    if hdr_bytes.len() > u16::MAX as usize || frame.payload.len() > MAX_FRAME_BYTES {
        return Err(io::Error::new(io::ErrorKind::InvalidData, "media frame too large"));
    }
    let mut prefix = Vec::with_capacity(15 + hdr_bytes.len());
    prefix.extend_from_slice(&frame.seq.to_be_bytes());
    prefix.push(u8::from(frame.needs_barrier));
    prefix.extend_from_slice(&(hdr_bytes.len() as u16).to_be_bytes());
    prefix.extend_from_slice(&(frame.payload.len() as u32).to_be_bytes());
    prefix.extend_from_slice(hdr_bytes);
    w.write_all(&prefix).await?;
    if !frame.payload.is_empty() {
        w.write_all(&frame.payload).await?;
    }
    Ok(())
}

#[allow(dead_code)]
pub async fn read_media<R: AsyncRead + Unpin>(r: &mut R) -> io::Result<MediaFrame> {
    let mut fixed = [0u8; 15];
    r.read_exact(&mut fixed).await?;
    let seq = u64::from_be_bytes(fixed[0..8].try_into().unwrap());
    let needs_barrier = fixed[8] != 0;
    let hdr_len = u16::from_be_bytes([fixed[9], fixed[10]]) as usize;
    let payload_len = u32::from_be_bytes([fixed[11], fixed[12], fixed[13], fixed[14]]) as usize;
    if payload_len > MAX_FRAME_BYTES {
        return Err(io::Error::new(
            io::ErrorKind::InvalidData,
            format!("incoming media frame too large ({payload_len} bytes)"),
        ));
    }
    let mut hdr_buf = vec![0u8; hdr_len];
    if hdr_len > 0 {
        r.read_exact(&mut hdr_buf).await?;
    }
    let mut payload = vec![0u8; payload_len];
    if payload_len > 0 {
        r.read_exact(&mut payload).await?;
    }
    Ok(MediaFrame {
        seq,
        needs_barrier,
        header: String::from_utf8_lossy(&hdr_buf).into_owned(),
        payload,
    })
}
