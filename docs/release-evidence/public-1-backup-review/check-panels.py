"""Supplement Vision with decoded frame checks. Not proof of correct rendering alone."""
import hashlib, io, zipfile
from PIL import Image

PANELS = ('08-lightning.png', '12-ark.png', '28-lightning-es.png', '47-ark-es.png')
# English and Spanish welcome frames seen in the PR 86 screenshot archive.
STALE = {'fc247314674b4f903c391e6b9268873890037d9b81647feed5336e1c9cc305da',
         '3cc62e174a18219187891ebd4e49d251e7d6bcd5cb6667a8509841cc9b196ccf'}

def frame(data):
    with Image.open(io.BytesIO(data)) as im:
        if im.format != 'PNG' or im.size != (1290, 2796) or im.is_animated:
            raise ValueError('unexpected simulator image')
        # Exclude the status bar and lower form; include the welcome logo and headings.
        pixels = im.convert('RGB').crop((0, 200, 1290, 1400))
        return hashlib.sha256(pixels.tobytes()).hexdigest()

def check(path, digest):
    data = path.read_bytes()
    if hashlib.sha256(data).hexdigest() != digest:
        raise ValueError('screenshot archive digest')
    with zipfile.ZipFile(io.BytesIO(data)) as z:
        names = ('01-welcome.png',) + PANELS
        if any(z.namelist().count(n) != 1 or z.getinfo(n).file_size > 24000000 for n in names):
            raise ValueError('missing, repeated or oversized panel')
        seen = STALE | {frame(z.read(names[0]))}
        rejected = []
        for name in PANELS:
            key = frame(z.read(name))
            if key in seen:
                rejected.append(name)
            seen.add(key)
        if rejected:
            raise ValueError('welcome or duplicate panel: ' + ', '.join(rejected))
