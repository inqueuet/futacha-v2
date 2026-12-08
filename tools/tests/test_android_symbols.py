import importlib.util
import shutil
from unittest import mock
from pathlib import Path
import struct
import tempfile
import unittest
import zipfile

spec = importlib.util.spec_from_file_location('android_symbols', Path(__file__).resolve().parents[1] / 'optimize-android-symbols.py')
symbols = importlib.util.module_from_spec(spec)
spec.loader.exec_module(symbols)


def elf(bits, private):
    header_size, section_size = (64, 64) if bits == 64 else (52, 40)
    names = b'\0.shstrtab\0.text\0.dynsym\0.symtab\0'
    data = bytearray(header_size)
    data[:7] = b'\x7fELF' + bytes([2 if bits == 64 else 1, 1, 1])
    sections = [(0,) * 10]
    for name, kind, flags, payload in [('.shstrtab', 3, 0, names), ('.text', 1, 6, b'code'),
                                        ('.dynsym', 11, 2, b'exports')] + ([('.symtab', 2, 0, b'private symbols')] if private else []):
        sections.append((names.index(name.encode()), kind, flags, 0, len(data), len(payload), 0, 0, 1, 0))
        data.extend(payload)
    offset = len(data)
    for section in sections:
        data.extend(struct.pack('<IIQQQQIIQQ' if bits == 64 else '<IIIIIIIIII', *section))
    struct.pack_into('<Q' if bits == 64 else '<I', data, 40 if bits == 64 else 32, offset)
    struct.pack_into('<HHH', data, 58 if bits == 64 else 46, section_size, len(sections), 1)
    return bytes(data)


class AndroidSymbolsTest(unittest.TestCase):
    def test_only_redundant_elf_copies_leave_aab_and_all_originals_remain_archived(self):
        for bits in [32, 64]:
            with self.subTest(bits=bits), tempfile.TemporaryDirectory() as directory:
                root = Path(directory)
                source = root / 'input' / 'abi'
                source.mkdir(parents=True)
                files = {'runtime.so.sym': elf(bits, False), 'tracking.so.sym': elf(bits, True), 'notice.txt': b'notice'}
                for name, data in files.items():
                    (source / name).write_bytes(data)
                removed = symbols.optimize([source.parent], root / 'out', root / 'all.zip')
                self.assertEqual(removed, ['abi/runtime.so.sym'])
                self.assertFalse((root / 'out/abi/runtime.so.sym').exists())
                self.assertEqual((root / 'out/abi/tracking.so.sym').read_bytes(), files['tracking.so.sym'])
                self.assertEqual((root / 'out/abi/notice.txt').read_bytes(), files['notice.txt'])
                with zipfile.ZipFile(root / 'all.zip') as archive:
                    for name, data in files.items():
                        self.assertEqual(archive.read('abi/' + name), data)
                        self.assertEqual((source / name).read_bytes(), data)
                # Gradle finalizes the extractor's own output directory.
                self.assertEqual(symbols.optimize([source.parent], source.parent, root / 'in-place.zip'), removed)
                self.assertFalse((source / 'runtime.so.sym').exists())
                self.assertEqual((source / 'tracking.so.sym').read_bytes(), files['tracking.so.sym'])
                with zipfile.ZipFile(root / 'in-place.zip') as archive:
                    for name, data in files.items():
                        self.assertEqual(archive.read('abi/' + name), data)

    def test_a_run_killed_between_the_two_renames_is_recovered_by_the_next_run(self):
        """Phase 11 audit: the next run found no input directory, wrote an empty result and replaced a good archive."""
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'symbols' / 'abi'
            source.mkdir(parents=True)
            (source / 'tracking.so.sym').write_bytes(elf(64, True))
            in_place = source.parent
            symbols.optimize([in_place], in_place, root / 'all.zip')
            # What a kill leaves: the output moved aside, the staged copy never renamed into place.
            in_place.rename(root / '.symbols.previous')
            (root / '.symbols.orphan').mkdir()
            self.assertEqual(symbols.optimize([in_place], in_place, root / 'all.zip'), [])
            self.assertEqual((source / 'tracking.so.sym').read_bytes(), elf(64, True))
            with zipfile.ZipFile(root / 'all.zip') as archive:
                self.assertEqual(archive.namelist(), ['abi/tracking.so.sym'])
            self.assertEqual(sorted(path.name for path in root.iterdir()), ['all.zip', 'symbols'])

    def test_a_missing_input_directory_fails_instead_of_writing_an_empty_archive(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            with self.assertRaises(FileNotFoundError):
                symbols.optimize([root / 'missing'], root / 'out', root / 'all.zip')
            self.assertFalse((root / 'all.zip').exists())

    def test_a_failure_part_way_keeps_the_input_and_the_previous_archive(self):
        # Audit D14: Gradle passes the extractor's own directory as input and output.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'input' / 'abi'
            source.mkdir(parents=True)
            files = {'a.so.sym': elf(64, True), 'b.so.sym': elf(64, True)}
            for name, data in files.items():
                (source / name).write_bytes(data)
            (root / 'all.zip').write_bytes(b'previous archive')
            calls = []
            copy = shutil.copyfile

            def failing_copy(src, dst, *args, **kwargs):
                calls.append(src)
                if len(calls) == 2:
                    raise OSError('disk full')
                return copy(src, dst, *args, **kwargs)

            with mock.patch.object(symbols.shutil, 'copyfile', failing_copy):
                with self.assertRaises(OSError):
                    symbols.optimize([source.parent], source.parent, root / 'all.zip')
            for name, data in files.items():
                self.assertEqual((source / name).read_bytes(), data)
            self.assertEqual((root / 'all.zip').read_bytes(), b'previous archive')
            self.assertEqual(sorted(p.name for p in root.iterdir()), ['all.zip', 'input'])

    def test_only_symbol_files_are_read_whole(self):
        # Audit D15: other files are streamed into the archive and the output.
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            source = root / 'input' / 'abi'
            source.mkdir(parents=True)
            (source / 'big.bin').write_bytes(b'x' * (3 << 20))
            (source / 'tracking.so.sym').write_bytes(elf(64, True))
            read = []
            original = Path.read_bytes

            def spy(path):
                read.append(path.name)
                return original(path)

            with mock.patch.object(Path, 'read_bytes', spy):
                symbols.optimize([source.parent], root / 'out', root / 'all.zip')
            self.assertEqual(read, ['tracking.so.sym'])
            self.assertEqual((root / 'out/abi/big.bin').stat().st_size, 3 << 20)
            with zipfile.ZipFile(root / 'all.zip') as archive:
                self.assertEqual(archive.getinfo('abi/big.bin').file_size, 3 << 20)


if __name__ == '__main__':
    unittest.main()
