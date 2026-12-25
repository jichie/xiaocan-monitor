# -*- coding: utf-8 -*-
"""
xiaocan-token extractor: scan WeChat mini-program runtime (WeChatAppEx.exe)
process memory and write auth header values to local files.

Windows only. Stdlib only. Never prints secret values to stdout.

Usage:
  python extract_token.py [--out DIR] [--name PREFIX] [--headers h1,h2,...]
                          [--process WeChatAppEx.exe,Weixin.exe]
"""
import argparse
import base64
import collections
import ctypes
import ctypes.wintypes as wt
import datetime
import json
import os
import re
import sys

PROCESS_VM_READ = 0x0010
PROCESS_QUERY_INFORMATION = 0x0400
MEM_COMMIT = 0x1000
MEM_PRIVATE = 0x20000
TH32CS_SNAPPROCESS = 0x2

DEFAULT_HEADERS = ['Sivir', 'Vayne', 'Teemo', 'Session-Id', 'Nami', 'Ashe']
JWT_RX = re.compile(rb'(eyJ[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,}\.[A-Za-z0-9_\-]{10,})')

k32 = ctypes.WinDLL('kernel32.dll', use_last_error=True)


class MBI(ctypes.Structure):
    _fields_ = [('BaseAddress', ctypes.c_void_p),
                ('AllocationBase', ctypes.c_void_p),
                ('AllocationProtect', wt.DWORD),
                ('RegionSize', ctypes.c_size_t),
                ('State', wt.DWORD),
                ('Protect', wt.DWORD),
                ('Type', wt.DWORD)]


class PROCESSENTRY32W(ctypes.Structure):
    _fields_ = [('dwSize', wt.DWORD),
                ('cntUsage', wt.DWORD),
                ('th32ProcessID', wt.DWORD),
                ('th32DefaultHeapID', ctypes.POINTER(ctypes.c_ulong)),
                ('th32ModuleID', wt.DWORD),
                ('cntThreads', wt.DWORD),
                ('th32ParentProcessID', wt.DWORD),
                ('pcPriClassBase', ctypes.c_long),
                ('dwFlags', wt.DWORD),
                ('szExeFile', wt.WCHAR * 260)]


k32.OpenProcess.restype = wt.HANDLE
k32.CreateToolhelp32Snapshot.restype = wt.HANDLE
k32.Process32FirstW.argtypes = [wt.HANDLE, ctypes.POINTER(PROCESSENTRY32W)]
k32.Process32NextW.argtypes = [wt.HANDLE, ctypes.POINTER(PROCESSENTRY32W)]


def list_pids_by_names(names):
    """Enumerate PIDs of the given process names via Win32 Toolhelp snapshot."""
    snap = k32.CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)
    if not snap or snap == wt.HANDLE(-1):
        return []
    wanted = {n.lower() for n in names}
    entry = PROCESSENTRY32W()
    entry.dwSize = ctypes.sizeof(entry)  # must be exactly sizeof(PROCESSENTRY32W) == 568
    pids = []
    ok = k32.Process32FirstW(snap, ctypes.byref(entry))
    while ok:
        if entry.szExeFile.lower() in wanted:
            pids.append(entry.th32ProcessID)
        ok = k32.Process32NextW(snap, ctypes.byref(entry))
    k32.CloseHandle(snap)
    return pids


def scan_pid(pid, header_names):
    """Return {kind: Counter(value -> occurrences)} for one process."""
    res = collections.defaultdict(collections.Counter)
    h = k32.OpenProcess(PROCESS_VM_READ | PROCESS_QUERY_INFORMATION, False, pid)
    if not h:
        res['#denied'][pid] = 1
        return res
    try:
        header_rxs = [(name, re.compile(
            re.escape(name.encode()) + rb'[:=][ ]*([A-Za-z0-9_\-.=]{3,600})'))
            for name in header_names]
        addr = 0
        mbi = MBI()
        sz = ctypes.sizeof(mbi)
        while addr < 0x7FFFFFFF0000:
            if not k32.VirtualQueryEx(h, ctypes.c_void_p(addr), ctypes.byref(mbi), sz):
                break
            size = mbi.RegionSize or 0
            base = mbi.BaseAddress or 0
            if (mbi.State == MEM_COMMIT and mbi.Type == MEM_PRIVATE
                    and mbi.Protect != 1 and not (mbi.Protect & 0x100)
                    and 0 < size <= 64 * 1024 * 1024):
                buf = (ctypes.c_char * size)()
                got = ctypes.c_size_t(0)
                if (k32.ReadProcessMemory(h, ctypes.c_void_p(base), buf, size,
                                          ctypes.byref(got)) and got.value):
                    data = buf.raw[:got.value]
                    for m in JWT_RX.finditer(data):
                        res['jwt'][m.group(1).decode('latin-1')] += 1
                    for name, rx in header_rxs:
                        for m in rx.finditer(data):
                            res[name][m.group(1).decode('latin-1')] += 1
            prev = base + size
            if prev <= addr:
                break
            addr = prev
    finally:
        k32.CloseHandle(h)
    return res


def jwt_exp(token):
    try:
        p = token.split('.')[1]
        p += '=' * (-len(p) % 4)
        return json.loads(base64.urlsafe_b64decode(p)).get('exp')
    except Exception:
        return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--out', default='.', help='output directory')
    ap.add_argument('--name', default='xiaocan', help='output file prefix')
    ap.add_argument('--headers', default=','.join(DEFAULT_HEADERS),
                    help='comma-separated header names to capture')
    ap.add_argument('--process', default='WeChatAppEx.exe',
                    help='comma-separated process names to scan')
    args = ap.parse_args()

    header_names = [h.strip() for h in args.headers.split(',') if h.strip()]
    procs = [p.strip() for p in args.process.split(',') if p.strip()]
    pids = list_pids_by_names(procs)
    if not pids:
        print('NO_PROCESS: 微信小程序运行时(%s)未运行。请先打开微信并进入目标小程序。' % ','.join(procs))
        sys.exit(2)

    agg = collections.defaultdict(collections.Counter)
    denied = 0
    for pid in pids:
        r = scan_pid(pid, header_names)
        denied += len(r.get('#denied', {}))
        for kind, counter in r.items():
            if kind == '#denied':
                continue
            for v, c in counter.items():
                agg[kind][v] += c

    # token = 完整三段 JWT，优先出现次数多、更长的
    pool = set(agg.get('jwt', {}))
    for v in agg.get(header_names[0], {}):  # usually the token header, e.g. Sivir
        if v.count('.') == 2 and len(v) > 80:
            pool.add(v)
    token = None
    if pool:
        token = sorted(pool, key=lambda v: (-agg['jwt'][v] - agg[header_names[0]][v], -len(v)))[0]

    if not token:
        print('NO_TOKEN: 进程在运行但没扫到 JWT。请确认：\n'
              '  1) 已在微信里打开目标小程序并停留在任一页面（触发过接口请求）\n'
              '  2) 必要时加 --process WeChatAppEx.exe,Weixin.exe 扩大扫描范围')
        sys.exit(3)

    data = {}
    for name in header_names:
        if agg.get(name):
            data[name] = agg[name].most_common(1)[0][0]
    data[header_names[0]] = token  # token 头强制用完整 JWT

    os.makedirs(args.out, exist_ok=True)
    out_json = os.path.join(args.out, args.name + '_headers.json')
    out_txt = os.path.join(args.out, args.name + '_headers.txt')
    with open(out_json, 'w', encoding='utf-8') as f:
        json.dump(data, f, ensure_ascii=False, indent=2)
    with open(out_txt, 'w', encoding='utf-8') as f:
        f.write('# extracted from local WeChat mini-program memory; treat as secrets\n')
        for k, v in data.items():
            f.write('%s: %s\n' % (k, v))

    exp = jwt_exp(token)
    msg = ['OK: saved %s / %s' % (out_json, out_txt),
           'token_len=%d segs=%d' % (len(token), token.count('.') + 1)]
    if exp:
        msg.append('token_exp=%s' % datetime.datetime.fromtimestamp(exp).strftime('%Y-%m-%d %H:%M:%S'))
    for name in header_names[1:4]:
        if name in data:
            msg.append('%s=%s' % (name, data[name][:24]))
    if denied:
        msg.append('denied_pids=%d' % denied)
    print(' | '.join(msg))


if __name__ == '__main__':
    main()
