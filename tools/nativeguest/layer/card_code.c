// Code of files on an SD card, part of libddexec.so (included by layer.c).
//
// Android mounts a card noexec, so code in a file there cannot be mapped to run. The segment that is asked for is
// copied inside once, and the copy is mapped in its place. Without the folder, or without room, it goes to memory.

#define CARD_CODE "/var/cache/droiddeck-card-code/"
#define CARD_CODE_DAY 86400

static u64 card_code_hash(u64 h, const void *data, u64 n) {
    for (u64 i = 0; i < n; i++) h = (h ^ ((const u8 *)data)[i]) * 0x100000001b3ul;
    return h;
}

// Where the segment of an ELF file that starts on page `off` ends: ld.so's first mapping is as long as the whole library
static u64 card_code_end(int fd, u64 off, u64 len, u64 size) {
    char head[4096] __attribute__((aligned(8)));
    u64 end = off + len < size ? off + len : size;
    i64 n = sc(67, fd, (i64)head, sizeof(head), 0, 0, 0);
    if (n < 64 || head[0] != 127 || head[1] != 'E' || head[2] != 'L' || head[3] != 'F' || head[4] != 2) return end;
    u64 at = *(const u64 *)(head + 32);
    u32 count = rd(head + 56, 2);
    for (u32 i = 0; i < count && at <= (u64)n && (u64)n - at >= 56; i++, at += 56) {
        u64 start = *(const u64 *)(head + at + 8), stop = start + *(const u64 *)(head + at + 32);
        if (rd(head + at, 4) == 1 && (rd(head + at + 4, 4) & 1) && (start & ~4095ul) == off && stop > off && stop < end) end = stop;
    }
    return end;
}

static i64 card_code_copy(int fd, int to, u64 off, u64 len) {
    i64 at = (i64)off;
    for (u64 left = len; left;) {
        i64 n = sc(71, to, fd, (i64)&at, (i64)left, 0, 0);
        if (n <= 0) return n ? n : -5;
        left -= (u64)n;
    }
    return 0;
}

static i64 card_code_file(int fd, u64 off, u64 len) {
    char from[SLOT_PATH_CAP], name[sizeof(layer_hdr.root) + sizeof(CARD_CODE) + 40];
    u64 st[16];
    if (!layer_hdr.root_len || sc(NR_FSTAT, fd, (i64)st, 0, 0, 0, 0) < 0) return ERR_NOENT;
    layer_fd_link(name, (uint32_t)fd);
    i64 n = sc(NR_READLINKAT, AT_FDCWD, (i64)name, (i64)from, sizeof(from), 0, 0);
    if (n <= 0 || from[0] != '/') return ERR_NOENT;
    u64 size = st[6], end = card_code_end(fd, off, len, size);
    if (end <= off) return ERR_NOENT;
    u64 part[4] = { off, end, size, st[11] }; // st[11]: the time it was written
    u64 h = card_code_hash(card_code_hash(0xcbf29ce484222325ul, from, (u64)n), part, sizeof(part));
    char *w = name;
    mcopy(w, layer_hdr.root, layer_hdr.root_len);
    w += layer_hdr.root_len;
    mcopy(w, CARD_CODE, sizeof(CARD_CODE) - 1);
    w += sizeof(CARD_CODE) - 1;
    for (int i = 60; i >= 0; i -= 4) *w++ = "0123456789abcdef"[h >> i & 15];
    *w = 0;
    i64 code = sc(NR_OPENAT, AT_FDCWD, (i64)name, 02000000, 0, 0, 0);
    if (code >= 0) {
        // What nothing has used for long is deleted by the app
        i64 now[2];
        if (sc(NR_FSTAT, code, (i64)st, 0, 0, 0, 0) == 0 && sc(113, 0, (i64)now, 0, 0, 0, 0) == 0 && now[0] - (i64)st[11] > CARD_CODE_DAY)
            sc(NR_UTIMENSAT, code, 0, 0, 0, 0, 0);
        return code;
    }
    char made[sizeof(name) + 16];
    mcopy(made, name, (u64)(w - name));
    char *m = made + (w - name);
    *m++ = '.';
    u32 tid = (u32)sc(NR_GETTID, 0, 0, 0, 0, 0, 0);
    do *m++ = (char)('0' + tid % 10); while (tid /= 10);
    *m = 0;
    sc(NR_UNLINKAT, AT_FDCWD, (i64)made, 0, 0, 0, 0);
    code = sc(NR_OPENAT, AT_FDCWD, (i64)made, 02000302, 0600, 0, 0); // O_RDWR | O_CREAT | O_EXCL | O_CLOEXEC
    if (code < 0) return code;
    i64 r = card_code_copy(fd, (int)code, off, end - off);
    if (!r) r = sc(NR_RENAMEAT, AT_FDCWD, (i64)made, AT_FDCWD, (i64)name, 0, 0);
    if (!r) return code;
    sc(NR_UNLINKAT, AT_FDCWD, (i64)made, 0, 0, 0, 0);
    sc(NR_CLOSE, code, 0, 0, 0, 0, 0);
    return r;
}

static i64 card_code_memory(u64 at, u64 len, u64 prot, u64 flags, int fd, u64 off) {
    i64 r = sc(NR_MMAP, (i64)at, (i64)len, 3, (i64)flags | 0x20, -1, 0);
    if (r < 0 && r > -4096) return r;
    for (u64 done = 0; done < len;) {
        i64 n = sc(67, fd, r + (i64)done, (i64)(len - done), (i64)(off + done), 0, 0);
        if (n < 0) { sc(NR_MUNMAP, r, (i64)len, 0, 0, 0, 0); return n; }
        if (!n) break;
        done += (u64)n;
    }
    for (u64 line = (u64)r; line < (u64)r + len; line += 16) __asm__ volatile("dc cvau, %0" : : "r"(line));
    __asm__ volatile("dsb ish");
    for (u64 line = (u64)r; line < (u64)r + len; line += 16) __asm__ volatile("ic ivau, %0" : : "r"(line));
    __asm__ volatile("dsb ish\n isb");
    i64 e = sc(226, r, (i64)len, (i64)prot, 0, 0, 0);
    if (!e) return r;
    sc(NR_MUNMAP, r, (i64)len, 0, 0, 0, 0);
    return e;
}

static i64 layer_map(u64 at, u64 len, u64 prot, u64 flags, int fd, u64 off) {
    i64 r = sc(NR_MMAP, (i64)at, (i64)len, (i64)prot, (i64)flags, fd, (i64)off);
    if ((r != -1 && r != ERR_ACCES) || !(prot & 4) || fd < 0 || (flags & 0x22) != 2) return r;
    i64 code = card_code_file(fd, off, len);
    if (code >= 0) {
        i64 c = sc(NR_MMAP, (i64)at, (i64)len, (i64)prot, (i64)flags, code, 0);
        sc(NR_CLOSE, code, 0, 0, 0, 0, 0);
        if (c >= 0 || c <= -4096) return c;
    }
    i64 m = card_code_memory(at, len, prot, flags, fd, off);
    return m < 0 && m > -4096 ? r : m;
}
