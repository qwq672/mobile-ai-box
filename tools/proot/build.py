#!/usr/bin/env python3
"""使用 Android NDK clang 交叉编译 AIBox 内置 proot 与 loader（v5.1.107.105 源码 + FAULT-DIAG 诊断补丁）。

用法（在仓库根目录执行）：
  python3 tools/proot/build.py

依赖：
  - ANDROID_HOME 指向 Android SDK（需已安装 NDK 26.x，用于交叉编译 aarch64 静态/PIE 可执行文件）
  - app/src/main/jniLibs/arm64-v8a/ 下已存在 libtalloc.so（SONAME 为 libtalloc.so）与 libandroid-shmem.so
  - 系统命令 patch、python3

输出：
  直接覆盖 app/src/main/jniLibs/arm64-v8a/libproot.so 与 libproot-loader.so。
"""
import os
import pathlib
import shutil
import subprocess
import sys
import tarfile
import urllib.request

REPO = pathlib.Path(__file__).resolve().parents[2]
WORK = pathlib.Path(__file__).resolve().parent / '.work'
PATCH_FILE = pathlib.Path(__file__).resolve().parent / 'aibox-diag.patch'
SRC_ZIP = WORK / 'proot.tar.gz'
SRC_ROOT = WORK / 'proot-5.1.107.105'
JNI = REPO / 'app/src/main/jniLibs/arm64-v8a'


def find_ndk_toolchain() -> pathlib.Path:
    env = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    sdk = pathlib.Path(env) if env else pathlib.Path('/opt/android-sdk')
    candidates = sorted((sdk / 'ndk').glob('*/toolchains/llvm/prebuilt/linux-x86_64'))
    if not candidates:
        raise SystemExit('未找到 NDK llvm 预编译工具链，请检查 ANDROID_HOME / NDK 安装')
    return candidates[-1]


def run(cmd, cwd=None):
    print('RUN:', ' '.join(map(str, cmd))[:180], flush=True)
    r = subprocess.run([str(c) for c in cmd], cwd=str(cwd) if cwd else None, capture_output=True, text=True)
    if r.returncode != 0:
        print(r.stdout[-3000:], file=sys.stderr)
        print(r.stderr[-6000:], file=sys.stderr)
        sys.exit(1)
    return r.stdout


def prepare_sources():
    WORK.mkdir(parents=True, exist_ok=True)
    if not SRC_ROOT.exists():
        if not SRC_ZIP.exists():
            url = 'https://github.com/termux/proot/archive/refs/tags/v5.1.107.105.tar.gz'
            print('下载源码:', url)
            urllib.request.urlretrieve(url, SRC_ZIP)
        with tarfile.open(SRC_ZIP, 'r:gz') as tf:
            tf.extractall(WORK)

    inc = WORK / 'include/sys'
    inc.mkdir(parents=True, exist_ok=True)
    if not (WORK / 'include/talloc.h').exists():
        talloc_tar = WORK / 'talloc.tar.gz'
        if not talloc_tar.exists():
            urllib.request.urlretrieve('https://www.samba.org/ftp/talloc/talloc-2.6.0.tar.gz', talloc_tar)
        with tarfile.open(talloc_tar, 'r:gz') as tf:
            m = next(m for m in tf.getmembers() if m.name.endswith('/talloc.h'))
            (WORK / 'include/talloc.h').write_bytes(tf.extractfile(m).read())

    shm_tar = WORK / 'libandroid-shmem.tar.gz'
    if not shm_tar.exists():
        urllib.request.urlretrieve(
            'https://github.com/termux/libandroid-shmem/archive/refs/heads/master.tar.gz', shm_tar
        )
    with tarfile.open(shm_tar, 'r:gz') as tf:
        m = next(m for m in tf.getmembers() if m.name.endswith('/shm.h'))
        (inc / 'shm.h').write_bytes(tf.extractfile(m).read())

    if not (WORK / '.patched').exists():
        run(['patch', '-p1', '-i', PATCH_FILE], cwd=SRC_ROOT)
        (WORK / '.patched').write_text('ok\n')

    (SRC_ROOT / 'src/build.h').write_text(
        '#ifndef BUILD_H\n#define BUILD_H\n#define VERSION "5.1.107.105"\n'
        '#define HAVE_PROCESS_VM\n#define HAVE_SECCOMP_FILTER\n#endif\n'
    )


def main():
    prepare_sources()
    tc = find_ndk_toolchain()
    cc = str(tc / 'bin/aarch64-linux-android24-clang')
    strip = str(tc / 'bin/llvm-strip')
    readelf = str(tc / 'bin/llvm-readelf')
    src = SRC_ROOT / 'src'
    build = WORK / 'out'
    build.mkdir(exist_ok=True)

    common = [
        '-D_FILE_OFFSET_BITS=64', '-D_GNU_SOURCE', '-DARG_MAX=131072',
        '-DVERSION="5.1.107.105"',
        '-DPROOT_UNBUNDLE_LOADER="/data/data/com.termux/files/usr/libexec/proot"',
        '-DWITH_LIBANDROID_SHMEM',
        f'-I{WORK}/include', f'-I{src}',
        '-Wall', '-Wextra', '-Wno-unused-parameter', '-Wno-sign-compare',
        '-O2', '-fPIC',
    ]

    run([cc] + common + ['-ffreestanding', '-c', src/'loader/loader.c', '-o', build/'loader64.o'])
    run([cc] + common + ['-ffreestanding', '-c', src/'loader/assembly.S', '-o', build/'assembly64.o'])
    run([
        cc, '-static', '-nostdlib',
        '-Wl,--build-id=none,-Ttext=0x5400000000,-z,max-page-size=16384,-z,noexecstack',
        '-o', build/'loader64.elf', build/'loader64.o', build/'assembly64.o',
    ])
    shutil.copy(build/'loader64.elf', build/'loader.stripped')
    run([strip, build/'loader.stripped'])

    syms = run([readelf, '-sW', build/'loader64.elf'])
    pw = st = None
    for line in syms.splitlines():
        parts = line.split()
        if len(parts) >= 8:
            if parts[7] == 'pokedata_workaround':
                pw = int(parts[1], 16)
            elif parts[7] == '_start':
                st = int(parts[1], 16)
    assert pw is not None and st is not None
    (build/'loader-info.c').write_text(
        f'#include <unistd.h>\nconst ssize_t offset_to_pokedata_workaround={pw - st};\n'
    )
    run([cc] + common + ['-c', build/'loader-info.c', '-o', build/'loader-info.o'])

    objs_rel = [
        'cli/cli.o', 'cli/proot.o', 'cli/note.o',
        'execve/enter.o', 'execve/exit.o', 'execve/shebang.o', 'execve/elf.o', 'execve/ldso.o', 'execve/auxv.o', 'execve/aoxp.o',
        'path/binding.o', 'path/glue.o', 'path/canon.o', 'path/f2fs-bug.o', 'path/path.o', 'path/proc.o', 'path/temp.o',
        'syscall/seccomp.o', 'syscall/syscall.o', 'syscall/chain.o', 'syscall/enter.o', 'syscall/exit.o', 'syscall/sysnum.o',
        'syscall/socket.o', 'syscall/heap.o', 'syscall/rlimit.o', 'syscall/pipe_shadow.o', 'syscall/netlink_fds.o',
        'tracee/tracee.o', 'tracee/mem.o', 'tracee/reg.o', 'tracee/event.o', 'tracee/seccomp.o', 'tracee/statx.o',
        'ptrace/ptrace.o', 'ptrace/user.o', 'ptrace/wait.o',
        'extension/extension.o', 'extension/ashmem_memfd/ashmem_memfd.o', 'extension/kompat/kompat.o',
        'extension/fake_id0/chown.o', 'extension/fake_id0/getsockopt.o', 'extension/fake_id0/sendmsg.o', 'extension/fake_id0/socket.o',
        'extension/fake_id0/open.o', 'extension/fake_id0/unlink.o', 'extension/fake_id0/rename.o', 'extension/fake_id0/chmod.o',
        'extension/fake_id0/utimensat.o', 'extension/fake_id0/access.o', 'extension/fake_id0/exec.o', 'extension/fake_id0/link.o',
        'extension/fake_id0/symlink.o', 'extension/fake_id0/mk.o', 'extension/fake_id0/stat.o', 'extension/fake_id0/helper_functions.o',
        'extension/fake_id0/fake_id0.o',
        'extension/hidden_files/hidden_files.o', 'extension/mountinfo/mountinfo.o', 'extension/port_switch/port_switch.o',
        'extension/sysvipc/sysvipc.o', 'extension/sysvipc/sysvipc_msg.o', 'extension/sysvipc/sysvipc_sem.o', 'extension/sysvipc/sysvipc_shm.o',
        'extension/link2symlink/link2symlink.o', 'extension/fix_symlink_size/fix_symlink_size.o',
    ]
    objs = []
    for rel in objs_rel:
        out = (build / rel).with_suffix('.o')
        out.parent.mkdir(parents=True, exist_ok=True)
        run([cc] + common + ['-c', src / rel.replace('.o', '.c'), '-o', out])
        objs.append(out)

    libproot_out = build / 'libproot.so'
    run([
        cc,
    ] + objs + [build/'loader-info.o'] + common + [
        f'-L{JNI}', '-ltalloc', '-landroid-shmem', '-llog',
        '-Wl,-rpath,$ORIGIN', '-Wl,-z,max-page-size=16384', '-Wl,-z,noexecstack', '-Wl,--build-id=none', '-pie',
        '-o', libproot_out,
    ])
    run([strip, libproot_out])
    shutil.copy(libproot_out, JNI / 'libproot.so')
    shutil.copy(build/'loader.stripped', JNI / 'libproot-loader.so')
    print('已写入 jniLibs/libproot.so 与 jniLibs/libproot-loader.so')


if __name__ == '__main__':
    main()
