#!/usr/bin/env python3
"""Fail if a 64-bit native library in an APK or AAB is not 16 KB ready (D41).

Google Play: apps targeting Android 15+ must support 16 KB memory pages on
64-bit devices; from 1 Feb 2027 updates that do not cannot be released.
Checks, for arm64-v8a and x86_64 libraries:
  1. every ELF LOAD segment is aligned to 16 KB or more (p_align >= 16384);
  2. in an APK, an uncompressed .so starts at a 16 KB boundary in the zip.
32-bit libraries are listed but not judged (the rule is for 64-bit devices).
Usage: check_16kb.py FILE.apk|FILE.aab [...]
"""
import struct
import sys
import zipfile

PAGE = 16384
ABIS_64 = ("arm64-v8a", "x86_64")


def load_alignments(data: bytes):
    """p_align of each PT_LOAD segment of a 64-bit little-endian ELF."""
    if data[:4] != b"\x7fELF":
        raise ValueError("not an ELF file")
    if data[4] != 2:
        raise ValueError("not a 64-bit ELF")
    e_phoff = struct.unpack_from("<Q", data, 0x20)[0]
    e_phentsize, e_phnum = struct.unpack_from("<HH", data, 0x36)
    out = []
    for i in range(e_phnum):
        off = e_phoff + i * e_phentsize
        p_type = struct.unpack_from("<I", data, off)[0]
        if p_type == 1:  # PT_LOAD
            out.append(struct.unpack_from("<Q", data, off + 0x30)[0])
    return out


def data_offset(zf: zipfile.ZipFile, info: zipfile.ZipInfo) -> int:
    """Where an entry's bytes start inside the zip file."""
    zf.fp.seek(info.header_offset)
    header = zf.fp.read(30)
    name_len, extra_len = struct.unpack_from("<HH", header, 26)
    return info.header_offset + 30 + name_len + extra_len


def check(path: str) -> int:
    problems = 0
    is_apk = path.endswith(".apk")
    with zipfile.ZipFile(path) as zf:
        libs = [i for i in zf.infolist() if i.filename.endswith(".so") and "/lib/" in "/" + i.filename]
        if not libs:
            print(f"{path}: no native libraries")
            return 0
        for info in libs:
            abi = info.filename.split("/")[-2]
            if abi not in ABIS_64:
                print(f"  skip (32-bit) {info.filename}")
                continue
            try:
                aligns = load_alignments(zf.read(info))
            except ValueError as e:
                print(f"  FAIL {info.filename}: {e}")
                problems += 1
                continue
            low = [a for a in aligns if a < PAGE]
            zip_ok = True
            if is_apk and info.compress_type == zipfile.ZIP_STORED:
                zip_ok = data_offset(zf, info) % PAGE == 0
            if low or not zip_ok:
                problems += 1
                why = []
                if low:
                    why.append(f"LOAD alignment {min(low)} < {PAGE}")
                if not zip_ok:
                    why.append("not on a 16 KB boundary in the APK")
                print(f"  FAIL {info.filename}: {', '.join(why)}")
            else:
                print(f"  ok   {info.filename} (LOAD align {min(aligns) if aligns else 'none'})")
    return problems


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    total = 0
    for p in argv[1:]:
        print(p)
        total += check(p)
    if total:
        print(f"16 KB check FAILED: {total} library problem(s).")
        return 1
    print("16 KB check passed.")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
