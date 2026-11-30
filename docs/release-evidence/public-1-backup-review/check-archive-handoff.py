"""Examine, but never extract or execute, a publisher unsigned device archive.

On the receiving side the hash and build MUST come from an independently
reviewed publisher receipt. This check does not authenticate a CI run or sign.
"""
import hashlib
import json
import plistlib
import re
import stat
import sys
import unicodedata
import zipfile

ROOT = "Kilowallet.xcarchive"
APP = ROOT + "/Products/Applications/Kilowallet.app"
LIMIT = 2 * 1024**3

def require(value, message):
    if not value:
        raise ValueError(message)

def check(path, digest, number):
    require(re.fullmatch(r"[0-9a-f]{64}", digest) and re.fullmatch(r"[1-9][0-9]*", number), "Missing reviewed digest or build")
    with open(path, "rb") as f:
        require(0 < f.seek(0, 2) <= LIMIT, "Unexpected archive size")
        f.seek(0); h = hashlib.sha256()
        for part in iter(lambda: f.read(1024**2), b""):
            h.update(part)
        require(h.hexdigest() == digest, "Archive differs from receipt")
        f.seek(0)
        with zipfile.ZipFile(f) as z:
            infos = z.infolist()
            require(len(infos) <= 20000 and sum(i.file_size for i in infos) <= LIMIT, "Archive exceeds inspection limits")
            seen = set(); dirs = set(); files = set(); spelling = {}
            for i in infos:
                name = i.filename.removesuffix("/")
                parts = name.split("/")
                require(i.orig_filename == i.filename and parts[0] == ROOT and not any(
                    p in ("", ".", "..") or any(ord(c)<32 or c in "\\:" for c in p) for p in parts), "Unexpected archive path")
                canon = tuple(unicodedata.normalize("NFD", p).casefold() for p in parts)
                require(canon not in seen and not (i.flag_bits & 1), "Duplicate or encrypted archive member")
                seen.add(canon)
                kind = stat.S_IFMT(i.external_attr >> 16)
                require(kind in (0, stat.S_IFDIR if i.is_dir() else stat.S_IFREG), "Unsupported archive member type")
                for idx in range(1,len(parts)+1):
                    key=canon[:idx]; value=tuple(parts[:idx])
                    require(spelling.setdefault(key,value)==value, "Ambiguous archive path spelling")
                dirs.update(canon[:idx] for idx in range(1,len(parts)))
                (dirs if i.is_dir() else files).add(canon)
                require(not any(p in ("embedded.mobileprovision","_codesignature") for p in canon), "Already provisioned or signed bundle")
                if len(parts)>2 and parts[1:3]==["Products","Applications"] and len(parts)>3:
                    require(parts[3]=="Kilowallet.app", "Unexpected second application")
            require(files.isdisjoint(dirs), "Conflicting files and directories")
            def plist(name):
                require(z.getinfo(name).file_size <= 1024**2, "Oversized plist")
                return plistlib.loads(z.read(name))
            archive = plist(ROOT+"/Info.plist")
            props = archive.get("ApplicationProperties",{})
            require(archive.get("ArchiveVersion")==2 and props.get("ApplicationPath")=="Applications/Kilowallet.app", "Unexpected archive application")
            app = plist(APP+"/Info.plist")
            keys = dict(CFBundleIdentifier="com.kilombino.kilowallet", CFBundleVersion=number,CFBundleShortVersionString="1.0.0")
            require(all(props.get(k)==app.get(k)==v for k,v in keys.items()), "App or archive identity differs")
            require(app.get("DTPlatformName")=="iphoneos" and app.get("CFBundlePackageType")=="APPL" and app.get("CFBundleExecutable")=="Kilowallet", "Unexpected product type")
            require(z.getinfo(APP+"/Kilowallet").file_size>0 and z.testzip() is None, "Missing executable or broken CRC")
            return dict(**keys, archiveSha256=digest, members=len(infos))

if __name__ == "__main__":
    print(json.dumps(check(*sys.argv[1:]),sort_keys=True))
