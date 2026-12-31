#ifndef DMABUF_TRIAL_H
#define DMABUF_TRIAL_H

#include <stdint.h>

#define DD_DMABUF_TRIAL_BINARY "libdddmabuftrial.so"
#define DD_DMABUF_TRIAL_FD 3
#define DD_DMABUF_TRIAL_ALIVE_FD 4
#define DD_DMABUF_TRIAL_LIMIT_MS 3000

enum dd_dmabuf_trial_result {
    DD_DMABUF_TRIAL_IMPORTED = 0,
    DD_DMABUF_TRIAL_REFUSED,
    DD_DMABUF_TRIAL_CRASHED,
    DD_DMABUF_TRIAL_TIMED_OUT,
    DD_DMABUF_TRIAL_NOT_RUN
};

enum dd_dmabuf_trial_result dd_dmabuf_trial_run(const char *binary, int fd, uint64_t size, int written, int limit_ms);
const char *dd_dmabuf_trial_name(enum dd_dmabuf_trial_result result);

#endif
