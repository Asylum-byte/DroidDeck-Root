"""Validate the JNI entry points and Android ELF dependency closure in the actual APK."""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile
from zipfile import ZipFile


SYSTEM = set('libc.so libm.so libdl.so liblog.so libandroid.so libz.so libvulkan.so libstdc++.so '
             'libGLESv2.so libGLESv3.so libEGL.so libnativewindow.so libjnigraphics.so libaaudio.so '
             'libOpenSLES.so libmediandk.so libcamera2ndk.so libsync.so libneuralnetworks.so'.split())
EXPORTS = ['Java_com_droiddeck_launcher_stores_StoresNative_nativeVersion',
           'Java_com_droiddeck_launcher_stores_gog_GogNative_nativeStart',
           'Java_com_droiddeck_launcher_stores_epic_EpicNative_nativeCall',
           'Java_com_droiddeck_launcher_stores_epic_EpicNative_nativeInstall',
           'Java_com_droiddeck_launcher_stores_amazon_AmazonNative_nativeCall',
           'Java_com_droiddeck_launcher_stores_amazon_AmazonNative_nativeInstall']
MIN_API = 26
SYMBOL_API = {'P': 28, 'Q': 29, 'R': 30, 'S': 31, 'T': 33, 'U': 34, 'V': 35}


def newer_than(min_api, dynamic, symbols, headers):
    found = []
    for line in symbols.splitlines():
        fields = line.split()
        if len(fields) < 8 or fields[4] != 'GLOBAL' or fields[6] != 'UND':
            continue
        version = re.search(r'@LIBC_([P-Z])$', fields[7])
        if version and SYMBOL_API.get(version[1], min_api + 1) > min_api:
            found.append(fields[7].split('@')[0])
    if min_api < 28 and re.search(r'\((?:ANDROID_)?RELR\)|^\s*0x0*6fffe000\s', dynamic, re.M):
        found.append('packed relocations')
    loaded = re.search(r'^\s*(?:DYNAMIC|INTERP)\s', headers, re.M)
    if min_api < 29 and loaded and re.search(r'^\s*TLS\s', headers, re.M):
        found.append('ELF thread-local storage')
    return found


def check(apk, readelf, stores=True):
    errors = []
    with tempfile.TemporaryDirectory() as temp, ZipFile(apk) as package:
        libraries = {}
        for name in package.namelist():
            if name.startswith('lib/arm64-v8a/') and name.endswith('.so'):
                path = Path(temp) / Path(name).name
                path.write_bytes(package.read(name))
                libraries[path.name] = path
        for name, path in libraries.items():
            dynamic = subprocess.check_output([readelf, '-d', str(path)], text=True)
            for dependency in re.findall(r'NEEDED.*\[(.*?)\]', dynamic):
                if dependency not in libraries and dependency not in SYSTEM:
                    errors.append(name + ' needs missing ' + dependency)
            symbols = subprocess.check_output([readelf, '--dyn-syms', '--wide', str(path)], text=True)
            headers = subprocess.check_output([readelf, '-l', '--wide', str(path)], text=True)
            errors += [f'{name} needs Android newer than API {MIN_API}: {feature}'
                       for feature in newer_than(MIN_API, dynamic, symbols, headers)]
        library = libraries.get('libdroiddeckstores.so')
        if stores:
            if library is None:
                errors.append('APK missing libdroiddeckstores.so')
            else:
                symbols = subprocess.check_output([readelf, '--dyn-syms', '--wide', str(library)], text=True)
                exports = {line.split()[-1] for line in symbols.splitlines()
                           if ' GLOBAL ' in line and ' UND ' not in line and line.split()}
                errors += ['Store library missing ' + symbol for symbol in EXPORTS if symbol not in exports]
        elif library is not None:
            errors.append('Rust was skipped but the APK contains a cached store library')
    return errors


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk')
    parser.add_argument('--readelf', default='readelf')
    parser.add_argument('--without-stores', action='store_true')
    args = parser.parse_args()
    errors = check(args.apk, args.readelf, not args.without_stores)
    if errors:
        parser.exit(1, '\n'.join(errors) + '\n')
    print('APK native exports and dependencies verified')
