#!/usr/bin/env python3
"""Builds capture/src/main/assets/blocked.bin, the sites Revela can block.

    python3 -I tools/blocklist/build.py <folder>

<folder> holds the lists as downloaded, both free to use for any purpose:
  sb-porn.txt, sb-gamb.txt     github.com/StevenBlack/hosts (MIT), alternates/{porn,gambling}-only/hosts
  blp-porn.txt, blp-gamb.txt   github.com/blocklistproject/Lists (public domain), {porn,gambling}.txt
  psl.dat                      github.com/publicsuffix/list, public_suffix_list.dat

The file holds no names, only the first five bytes of each name's SHA-256, in order,
as differences written seven bits at a time (low bits first, high bit: more follows).
"""
import hashlib, pathlib, re, sys

here = pathlib.Path(__file__).resolve().parent
lists = pathlib.Path(sys.argv[1])


def words(path):
    return [w for line in path.read_text().splitlines() for w in line.split('#')[0].split()]


def hosts(path):
    for line in path.read_text(encoding='utf-8', errors='ignore').splitlines():
        parts = line.split('#')[0].split()
        if len(parts) == 2:
            host = parts[1].lower().strip('.').removeprefix('www.')
            if '.' in host and re.fullmatch(r'[a-z0-9._-]+', host) and not host.replace('.', '').isdigit():
                yield host


def under(host, names):
    """Whether host or anything it belongs to is one of names."""
    parts = host.split('.')
    return any('.'.join(parts[i:]) in names for i in range(len(parts) - 1))


allowed = set(words(here / 'allow.txt'))
suffixes = {l.split()[0].lstrip('*.!') for l in (lists / 'psl.dat').read_text(encoding='utf-8').splitlines()
            if l.strip() and not l.startswith('//')}
names = {h for f in ('sb-porn', 'sb-gamb', 'blp-porn', 'blp-gamb') for h in hosts(lists / f'{f}.txt')}
shared = names & suffixes
names = {h for h in names - shared if not under(h, allowed)} | set(words(here / 'extra.txt'))
names = {h for h in names if not under(h.split('.', 1)[1], names)}

keys = sorted({int.from_bytes(hashlib.sha256(h.encode()).digest()[:5], 'big') for h in names})
out, last = bytearray(), 0
for key in keys:
    step, last = key - last, key
    while step > 127:
        out.append(step & 127 | 128)
        step >>= 7
    out.append(step)
target = here.parents[1] / 'capture/src/main/assets/blocked.bin'
target.parent.mkdir(parents=True, exist_ok=True)
target.write_bytes(out)
print(f'{len(keys)} sites, {len(out)} bytes; left out as shared by many: {sorted(shared)}')
