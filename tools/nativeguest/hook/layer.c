// Part of libddnatv-hook.so, included by ddnatv-hook.c (one translation unit, so the
// parts share their static functions and are built with the same command as before).
//
// The system call layer (../layer/layer.c, in libddexec.so): the calls it catches are made here, by the same
// wrappers the program's C library calls go through.

#ifndef DDNATV_HOST_TEST
#if defined(__aarch64__)

static long layer_call(long nr, const uint64_t *a) {
    int kept = errno;
    long r;
    switch (nr) {
    case SYS_wait4: r = wait4((pid_t)a[0], (int *)a[1], (int)a[2], (struct rusage *)a[3]); break;
    case SYS_waitid:
        r = a[4] ? syscall(nr, a[0], a[1], a[2], a[3], a[4], 0)
                 : waitid((idtype_t)a[0], (id_t)a[1], (siginfo_t *)a[2], (int)a[3]);
        break;
    case SYS_kill: r = kill((pid_t)a[0], (int)a[1]); break;
    case SYS_getppid: r = getppid(); break;
    case SYS_clone: r = hooked_fork(raw_fork); break;
    case SYS_getcwd: {
        if (!a[0] || !a[1]) { // the C library would allocate one
            r = call_orig_syscall(nr, a[0], a[1], 0, 0, 0, 0);
            break;
        }
        char *cwd = getcwd((char *)a[0], (size_t)a[1]);
        r = cwd ? (long)strlen(cwd) + 1 : -1;
        break;
    }
    case SYS_newfstatat:
        if ((a[3] & AT_EMPTY_PATH) && !*(const char *)a[1]) {
            r = call_orig_syscall(nr, a[0], a[1], a[2], a[3], 0, 0);
            if (r == 0) apply_stat_emulation((struct stat *)a[2]);
        } else {
            r = fstatat((int)a[0], (const char *)a[1], (struct stat *)a[2], (int)a[3]);
        }
        break;
    case SYS_statfs: r = statfs((const char *)a[0], (struct statfs *)a[1]); break;
    case SYS_setxattr: r = setxattr((const char *)a[0], (const char *)a[1], (const void *)a[2], a[3], (int)a[4]); break;
    case SYS_lsetxattr: r = lsetxattr((const char *)a[0], (const char *)a[1], (const void *)a[2], a[3], (int)a[4]); break;
    case SYS_getxattr: r = getxattr((const char *)a[0], (const char *)a[1], (void *)a[2], a[3]); break;
    case SYS_lgetxattr: r = lgetxattr((const char *)a[0], (const char *)a[1], (void *)a[2], a[3]); break;
    case SYS_listxattr: r = listxattr((const char *)a[0], (char *)a[1], a[2]); break;
    case SYS_llistxattr: r = llistxattr((const char *)a[0], (char *)a[1], a[2]); break;
    case SYS_removexattr: r = removexattr((const char *)a[0], (const char *)a[1]); break;
    case SYS_lremovexattr: r = lremovexattr((const char *)a[0], (const char *)a[1]); break;
    case SYS_sendto:
        r = sendto((int)a[0], (const void *)a[1], a[2], (int)a[3], (const struct sockaddr *)a[4], (socklen_t)a[5]);
        break;
    default: r = syscall(nr, a[0], a[1], a[2], a[3], a[4], a[5]); break;
    }
    if (r == -1) r = -errno;
    errno = kept;
    return r;
}

__attribute__((constructor(104))) static void join_layer(void) {
    if (g_layer) g_layer->call = layer_call;
}

#endif
#endif /* !DDNATV_HOST_TEST */
