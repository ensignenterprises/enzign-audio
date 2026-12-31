#ifndef KOKORO_RUNTIME_H
#define KOKORO_RUNTIME_H

#include <stddef.h>
#include <stdint.h>

typedef struct KokoroSession KokoroSession;

typedef struct {
    const float *samples;
    const int64_t *frames;
    size_t sample_count;
    size_t frame_count;
    void *waveform;
    void *duration;
} KokoroResult;

KokoroSession *kokoro_open(const char *path, int *invalid_model);
void kokoro_close(KokoroSession *session);
/** Ends a running kokoro_synthesize from another thread. It then returns 0. */
void kokoro_interrupt(KokoroSession *session);
/* Mono 16 kHz input, 510 x 256 float output. Returns -1 for insufficient speech. */
int kokoro_enroll(KokoroSession *session, float *pcm, size_t count, float *pack, size_t capacity);
int kokoro_synthesize(KokoroSession *session, int64_t *ids, size_t count,
                      float *style, float speed, KokoroResult *result);
void kokoro_release_result(KokoroSession *session, KokoroResult *result);

#endif
