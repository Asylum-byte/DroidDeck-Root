import importlib.util
from pathlib import Path
import unittest


ROOT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location('check_android_libraries',
                                              ROOT / 'tools/release/check_android_libraries.py')
CHECK = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CHECK)


def undefined(name, bind='GLOBAL', section='UND'):
    return f'   376: 0000000000000000     0 FUNC    {bind} DEFAULT  {section} {name}'


class CheckAndroidLibrariesTest(unittest.TestCase):
    def newer(self, min_api=26, dynamic='', symbols='', headers=''):
        return CHECK.newer_than(min_api, dynamic, symbols, headers)

    def test_a_function_newer_than_the_oldest_supported_android_is_reported(self):
        self.assertEqual(['timespec_get'], self.newer(symbols=undefined('timespec_get@LIBC_Q')))
        self.assertEqual([], self.newer(29, symbols=undefined('timespec_get@LIBC_Q')))
        self.assertEqual(['future'], self.newer(35, symbols=undefined('future@LIBC_W')))

    def test_functions_that_are_present_optional_or_exported_are_accepted(self):
        for symbol in (undefined('malloc@LIBC'), undefined('getrandom@LIBC_P', bind='WEAK'),
                       undefined('timespec_get@LIBC_Q', section='14'), undefined('memfd_create')):
            with self.subTest(symbol=symbol):
                self.assertEqual([], self.newer(symbols=symbol))

    def test_packed_relocations_need_android_9(self):
        for tag in ('  0x0000000000000024 (RELR)  0x1000', '  0x000000006fffe000 (ANDROID_RELR)  0x1000',
                    '  0x000000006fffe000 (Operating System specific: 6fffe000)  0x1000'):
            with self.subTest(tag=tag):
                self.assertEqual(['packed relocations'], self.newer(dynamic=tag))
                self.assertEqual([], self.newer(28, dynamic=tag))
        self.assertEqual([], self.newer(dynamic='  0x0000000000000007 (RELA)  0x1000'))

    def test_elf_thread_local_storage_needs_android_10(self):
        header = '  TLS            0x001000 0x0000000000001000 0x0000000000001000 0x000000 0x000008 RW  0x8'
        for loaded in ('  DYNAMIC        0x001100 0x0000000000001100 0x0000000000001100 0x000100 0x000100 RW  0x8',
                       '  INTERP         0x000238 0x0000000000000238 0x0000000000000238 0x000015 0x000015 R   0x1'):
            with self.subTest(loaded=loaded):
                headers = header + '\n' + loaded
                self.assertEqual(['ELF thread-local storage'], self.newer(headers=headers))
                self.assertEqual([], self.newer(29, headers=headers))

    def test_a_static_program_brings_its_own_thread_local_storage(self):
        headers = ('  LOAD           0x000000 0x0000000000200000 0x0000000000200000 0x03b5f8 0x03b5f8 R E 0x4000\n'
                   '  TLS            0x03b600 0x000000000023f600 0x000000000023f600 0x000000 0x000000 R   0x40')
        self.assertEqual([], self.newer(headers=headers))

    def test_the_venus_server_is_built_for_the_oldest_android_the_app_supports(self):
        gradle = (ROOT / 'app/build.gradle').read_text()
        self.assertIn(f'minSdkVersion {CHECK.MIN_API}\n', gradle)
        self.assertIn(f'\nAPI={CHECK.MIN_API}\n', (ROOT / 'tools/venus/ci-build.sh').read_text())


if __name__ == '__main__':
    unittest.main()
