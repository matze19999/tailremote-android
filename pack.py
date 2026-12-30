"""Merge Android resources, Dalvik bytecode and uncompressed native libraries."""

import sys
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile


def main() -> None:
    resources, output, dex, arm64, x86_64 = sys.argv[1:]
    with ZipFile(resources) as source, ZipFile(output, "w") as apk:
        for info in source.infolist():
            apk.writestr(info, source.read(info))
        apk.write(dex, "classes.dex", ZIP_DEFLATED)
        apk.write(arm64, "lib/arm64-v8a/libtailremote_android.so", ZIP_STORED)
        apk.write(x86_64, "lib/x86_64/libtailremote_android.so", ZIP_STORED)


if __name__ == "__main__":
    main()
