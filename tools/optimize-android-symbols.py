#!/usr/bin/env python3
"""Keep useful native symbols in the AAB and archive the complete originals."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import struct
import tempfile
import zipfile


def has_debug_symbols(data):
    # Unknown formats are retained conservatively.
    if data[:4] != b'\x7fELF':
        return True
    endian = '<' if data[5] == 1 else '>'
    if data[4] == 2:
        offset = struct.unpack_from(endian + 'Q', data, 40)[0]
        size, count, strings = struct.unpack_from(endian + 'HHH', data, 58)
        fmt = endian + 'IIQQQQIIQQ'
    elif data[4] == 1:
        offset = struct.unpack_from(endian + 'I', data, 32)[0]
        size, count, strings = struct.unpack_from(endian + 'HHH', data, 46)
        fmt = endian + 'IIIIIIIIII'
    else:
        return True
    sections = [struct.unpack_from(fmt, data, offset + i * size) for i in range(count)]
    if not sections or strings >= len(sections):
        return True
    table = sections[strings]
    names = data[table[4]:table[4] + table[5]]
    for section in sections:
        name = names[section[0]:].split(b'\0', 1)[0]
        if section[5] and (section[1] == 2 or name.startswith((b'.debug_', b'.zdebug_', b'.gnu_debug'))):
            return True
    # An already-stripped ELF with only dynamic exports contributes no new
    # debug information. Its executable is already present under base/lib.
    return False


def _sha256(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1 << 20), b''):
            digest.update(block)
    return digest.hexdigest()


def _scan(inputs):
    # One file in memory at a time (D15): only names, hashes and the keep/drop decision are kept.
    files = {}
    for directory in inputs:
        # rglob on a missing directory yields nothing: an empty result would then replace a good archive.
        if not directory.is_dir():
            raise FileNotFoundError('Native symbol input is missing: ' + str(directory))
        for source in sorted(directory.rglob('*')):
            if not source.is_file():
                continue
            relative = source.relative_to(directory).as_posix()
            digest = _sha256(source)
            if relative in files:
                if files[relative][1] != digest:
                    raise ValueError('Conflicting native symbols: ' + relative)
                continue
            keep = True
            if relative.endswith('.sym'):
                keep = has_debug_symbols(source.read_bytes())
            files[relative] = (source, digest, keep)
    return files


def _recover_interrupted_swap(output):
    """A run killed between the two renames of the swap left no output, only `.<name>.previous` (the input, when
    Gradle passes one directory as both). Put it back, and drop staging directories no run will finish."""
    previous = output.with_name('.' + output.name + '.previous')
    if previous.exists():
        if output.exists():
            shutil.rmtree(previous)
        else:
            os.replace(previous, output)
    if output.parent.is_dir():
        for stale in output.parent.glob('.' + output.name + '.*'):
            if stale.is_dir() and stale != previous:
                shutil.rmtree(stale, ignore_errors=True)


def optimize(inputs, output, archive):
    """Writes both results beside their targets and swaps them in only after both are complete (D14).

    Gradle passes the extractor's own directory as input and output, so the input must survive any failure.
    """
    _recover_interrupted_swap(output)
    files = _scan(inputs)
    output.parent.mkdir(parents=True, exist_ok=True)
    archive.parent.mkdir(parents=True, exist_ok=True)
    staged_output = Path(tempfile.mkdtemp(prefix='.' + output.name + '.', dir=output.parent))
    staged_archive = archive.with_name('.' + archive.name + '.partial')
    removed = []
    try:
        with zipfile.ZipFile(staged_archive, 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as complete:
            for relative, (source, digest, keep) in files.items():
                with source.open('rb') as stream, complete.open(relative, 'w') as entry:
                    shutil.copyfileobj(stream, entry, 1 << 20)
                if not keep:
                    removed.append(relative)
                    continue
                target = staged_output / relative
                target.parent.mkdir(parents=True, exist_ok=True)
                shutil.copyfile(source, target)
                if _sha256(target) != digest:
                    raise OSError('Copy changed while staging: ' + relative)
        with zipfile.ZipFile(staged_archive) as check:
            if check.testzip() is not None or len(check.namelist()) != len(files):
                raise OSError('Incomplete symbol archive')
    except BaseException:
        shutil.rmtree(staged_output, ignore_errors=True)
        staged_archive.unlink(missing_ok=True)
        raise
    os.replace(staged_archive, archive)
    previous = None
    if output.exists():
        previous = output.with_name('.' + output.name + '.previous')
        if previous.exists():
            shutil.rmtree(previous)
        os.replace(output, previous)
    os.replace(staged_output, output)
    if previous is not None:
        shutil.rmtree(previous)
    return removed


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--inputs', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--archive', type=Path, required=True)
    args = parser.parse_args()
    removed = optimize([Path(p) for p in json.loads(args.inputs.read_text(encoding='utf-8'))],
                       args.output, args.archive)
    print('Excluded %d symbol copies with no debug information; originals archived at %s' % (len(removed), args.archive))
