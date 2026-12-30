//! Minimal gzip (RFC 1952) unwrapping around miniz_oxide's inflate.

use crate::kmap::Error;

const FTEXT_HCRC: u8 = 0x02;
const FEXTRA: u8 = 0x04;
const FNAME: u8 = 0x08;
const FCOMMENT: u8 = 0x10;

/// Decompresses one gzip member, refusing output larger than `limit` bytes.
pub fn gunzip(data: &[u8], limit: usize) -> Result<Vec<u8>, Error> {
    if data.len() < 18 || data[0] != 0x1f || data[1] != 0x8b || data[2] != 8 {
        return Err(Error::NotKmap);
    }
    let flags = data[3];
    let mut i = 10;
    if flags & FEXTRA != 0 {
        let n = *data.get(i).ok_or(Error::Truncated)? as usize | (*data.get(i + 1).ok_or(Error::Truncated)? as usize) << 8;
        i += 2 + n;
    }
    for flag in [FNAME, FCOMMENT] {
        if flags & flag != 0 {
            while *data.get(i).ok_or(Error::Truncated)? != 0 {
                i += 1;
            }
            i += 1;
        }
    }
    if flags & FTEXT_HCRC != 0 {
        i += 2;
    }
    if i >= data.len() {
        return Err(Error::Truncated);
    }
    miniz_oxide::inflate::decompress_to_vec_with_limit(&data[i..], limit).map_err(|_| Error::Bad("gzip data"))
}
