# The system call layer

The native userland runs guest programs directly and changes what they see by wrapping the C library's
functions (`tools/nativeguest/hook`). Programs that make their system calls themselves never reach those
wrappers: FEX, Go and static programs, a C library other than glibc. This layer answers their calls.

It is part of `libddexec.so`, which starts every guest program. With `DDNATV_LAYER=1` it installs a seccomp
filter before it loads the program. The filter hands the calls that need the guest's view (paths, starting
programs, ids, signals to other processes) to a `SIGSYS` handler, and lets everything else through.

## Where things are

| Address | What |
|---|---|
| `DDL_LDSO` | ld.so, whose calls the layer recognises by this place |
| `DDL_LIBC` | the C library, the hook and the session preloads, each in a slot of its own |
| `DDL_LOADER` | `libddexec.so`, linked to this address |
| `DDL_SHARED` | `struct ddl_shared` (`layer_abi.h`), at a fixed place for the hook and for `ddsnap` |

The loader comes last because the kernel puts the heap at a random place in the gigabyte above it. With the
libraries up there, one start of FEX in 300 found the page after its heap taken and stopped.

The filter lets calls from the window (the last three) pass. That is why ld.so's mappings of those few libraries are placed
in it: the hook has already done its work when it calls the C library, and its calls must not be trapped again.

## How a call is answered

1. The handler moves to a stack of the layer's. The call may come from a goroutine with a few kilobytes left.
2. When the program has the hook, the hook's own wrapper answers (`hook/layer.c`), so there is one
   implementation of the guest's view. Otherwise `gosys/gosys.c` does, which Go programs already used.
3. Pointers are checked first. A bad one goes to the kernel as it is, so the program gets its `EFAULT`.
4. The handler returns with the signal mask of that moment, since the call or a handler that ran meanwhile may
   have changed it, and makes its own `rt_sigreturn` from inside the window.

`SIGSYS` must never be blocked, or the next trapped call ends the program. So it is taken out of every mask that
a program sets, and `rt_sigreturn` is trapped because the mask in a signal's frame can be written to (FEX does).

A signal that arrives while a call is being answered is delivered on the layer's stack, and the program's handler
runs there. That is why the stacks are 1 MB. Only the pages that were used take memory.

A filter outlives `execve()` and a handler does not. A program that the kernel started itself would die at its
first trapped call, so under the layer every 64-bit ARM program starts in `libddexec.so`, Android's own too.

An Android program's calls go to the kernel as they are, so its handler stays on the stack the call was made on. Bionic
Wine needs that: it tells by the stack whether a signal came during a system call, and ends the game when it finds a
stack it does not know. Only starting a program uses the layer's stack there.

Bionic Wine's static preloader is refused with `EACCES`, as Android does without the layer, and Wine then starts its
loader. Started from here, the preloader maps Android's linker itself, which looks for an Android program by a guest path.

## Switches

- `DDNATV_LAYER=1` turns it on for a program and everything it starts. It cannot be turned off again below that.
- `DDNATV_LAYER=0` makes the loader unmap itself before it jumps to the program. `ddsnap restore` runs this way:
  the memory it puts back has a layer in the same place.

## Why a filter with a handler

- `PR_SET_SYSCALL_USER_DISPATCH`, which Wine uses on x86, is not in Android's arm64 kernels (`EINVAL` on 5.4 and 6.6). It is also set per thread and ends at `execve()`.
- `SECCOMP_RET_USER_NOTIF` hands each call to another process, as `ptrace` does for proot. That process cannot make
  `execve()`, `fork()` or `chdir()` for the program.

## Libraries on an SD card

The app can keep large files of the system, Steam, Proton and the x86 libraries on a card (`CardPrograms.kt`), each
behind a link. Android mounts cards `noexec`: the kernel maps a file from there for reading, never to run it.

- `card_code.c` answers the loader's `mmap()` of a code segment that the kernel refuses. It copies that segment, not the
  library, to `/var/cache/droiddeck-card-code` and maps the copy. The name is a hash of the file's path, size and time and
  of the segment, so a changed library gets a new copy. Without room for one the code goes to memory.
- The hook shows such a link as the file it stands for (`leads_to_card_file()` in `hook/paths.c`): `lstat()`, `readlink()`,
  `readdir()`, `O_NOFOLLOW` and `realpath()` do not tell it from one inside. `cp -a` copies the file, and FEX, which follows
  links inside its root only, finds its libraries.
- Programs and scripts stay inside, as Android starts nothing from a card.

## Session snapshots

A saved process keeps the layer's memory, but a filter cannot be saved. `ddsnap` calls `ddl_shared.install`
in the restored process before it creates the other threads, which inherit the filter and return
into their saved state through `ddl_shared.leave`. While saving, it makes its injected calls from inside the window, since the filter would trap them anywhere else.

## Limits

- `fstat()` by its own number is not caught: x86 programs make it tens of thousands of times while a game starts.
  A program without the hook sees the app's user there as the owner, and root in `fstatat()` and `statx()`.
- An Android program gets its path as `argv[0]`, whatever name it was started under: Android's linker, which has to
  be started in its place, takes the path from there.
- A program that installs a `SIGSYS` handler of its own is told that it did; the layer's stays.
- A debugger that stops at signals sees a `SIGSYS` for each trapped call.
- A trapped call costs about 2 µs more than one that is let through. Calls that are not in the list cost about
  20 ns more, the price of having a second filter.

## Checks

`tools/tests/native/layer_calls.c` makes each kind of call past the C library, from a small stack, from
threads, after `fork()` and `vfork()`, with bad pointers and around signal handlers. It is run dynamically linked and static.
