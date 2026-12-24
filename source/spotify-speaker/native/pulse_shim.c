/*
 * Minimal stand-in for libpulse.so.0 on Android.
 * Soloist talks to it as if it were PulseAudio; it passes PCM (s16le stereo) over a FIFO to the Java app,
 * which plays it with AudioTrack. Only the functions Soloist calls exist here.
 *
 * FIFO packet: 'L' 'S' type(1) 0 length(u32 LE) data
 *   1 = sample rate (u32), 2 = PCM, 3 = pause, 4 = resume, 5 = flush
 */
#define _GNU_SOURCE
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <pulse/pulseaudio.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>
#include <unistd.h>

#define LOG(...) do { fprintf(stderr, "[loa-audio] " __VA_ARGS__); fputc('\n', stderr); } while (0)
#define API __attribute__((visibility("default")))

typedef struct event { struct event *next; void (*run)(void *); void *arg; } event;

struct pa_threaded_mainloop {
    pthread_mutex_t lock;      /* recursive */
    pthread_cond_t cond;       /* pa_threaded_mainloop_signal / wait */
    pthread_cond_t wake;       /* wakes the event thread */
    pthread_t thread;
    int running;
    int depth;                 /* how many times the owning thread has nested the lock */
    event *head, *tail;
};
struct pa_operation { int refs; pa_operation_state_t state; };
struct pa_proplist { int unused; };
struct pa_context {
    pa_threaded_mainloop *m;
    int refs;
    pa_context_state_t state;
    pa_context_notify_cb_t state_cb; void *state_ud;
    pa_context_subscribe_cb_t sub_cb; void *sub_ud;
    pa_cvolume volume;
    pa_stream *stream;
};
struct pa_stream {
    pa_context *c;
    int refs;
    pa_stream_state_t state;
    pa_sample_spec spec;
    pa_stream_notify_cb_t state_cb, started_cb, underflow_cb;
    void *state_ud, *started_ud, *underflow_ud;
    uint8_t *ring;
    size_t size, fill, rd;     /* rd: read position in the ring */
    size_t target;             /* wanted buffer level; size may be larger if Soloist overwrites */
    int64_t next_report;
    size_t prebuf;
    int64_t write_index, read_index;
    int corked, playing, quit, thread_on;
    unsigned generation;       /* bumped on flush, to drop a block still being sent */
    pthread_cond_t data;
    pthread_t thread;
    pa_timing_info timing;
};

/* There is only one event loop; the pulse API passes the api pointer, not the mainloop. */
static pa_threaded_mainloop *the_loop;
static pa_mainloop_api the_api;
static pthread_mutex_t io_lock = PTHREAD_MUTEX_INITIALIZER;
static int fifo = -1;

/* ---------- FIFO ---------- */

static int send_all(const void *data, size_t n) {
    const uint8_t *p = data;
    while (n) {
        ssize_t k = write(fifo, p, n);
        if (k < 0) {
            if (errno == EINTR) continue;
            LOG("FIFO write failed: %s", strerror(errno));
            close(fifo); fifo = -1;
            return -1;
        }
        p += k; n -= (size_t) k;
    }
    return 0;
}

static void packet(uint8_t type, const void *data, uint32_t len) {
    uint8_t h[8] = {'L', 'S', type, 0, len & 255, (len >> 8) & 255, (len >> 16) & 255, len >> 24};
    pthread_mutex_lock(&io_lock);
    if (fifo < 0) {
        const char *path = getenv("LOA_AUDIO_FIFO");
        if (path) fifo = open(path, O_WRONLY | O_CLOEXEC | O_NONBLOCK); /* do not hang if the app is not reading yet */
        if (fifo >= 0) {
            fcntl(fifo, F_SETFL, fcntl(fifo, F_GETFL) & ~O_NONBLOCK);
            fcntl(fifo, 1031 /* F_SETPIPE_SZ */, 16384);
        }
    }
    if (fifo >= 0 && send_all(h, 8) == 0 && len) send_all(data, len);
    pthread_mutex_unlock(&io_lock);
}

/* ---------- Event loop ---------- */

static void lock_m(pa_threaded_mainloop *m) { pthread_mutex_lock(&m->lock); m->depth++; }
static void unlock_m(pa_threaded_mainloop *m) { m->depth--; pthread_mutex_unlock(&m->lock); }

/* Wait, fully releasing the lock even when it is nested. */
static void wait_m(pa_threaded_mainloop *m, pthread_cond_t *c, int ms) {
    int depth = m->depth;
    for (int i = 1; i < depth; i++) pthread_mutex_unlock(&m->lock);
    m->depth = 0;
    if (ms > 0) {
        struct timespec t;
        clock_gettime(CLOCK_REALTIME, &t);
        t.tv_nsec += (long) ms * 1000000L;
        t.tv_sec += t.tv_nsec / 1000000000L;
        t.tv_nsec %= 1000000000L;
        pthread_cond_timedwait(c, &m->lock, &t);
    } else {
        pthread_cond_wait(c, &m->lock);
    }
    for (int i = 1; i < depth; i++) pthread_mutex_lock(&m->lock);
    m->depth = depth;
}

static void post(void (*run)(void *), void *arg) {
    pa_threaded_mainloop *m = the_loop;
    event *e = calloc(1, sizeof *e);
    e->run = run; e->arg = arg;
    lock_m(m);
    if (m->tail) m->tail->next = e; else m->head = e;
    m->tail = e;
    pthread_cond_signal(&m->wake);
    unlock_m(m);
}

static void *loop_main(void *arg) {
    pa_threaded_mainloop *m = arg;
    lock_m(m);
    while (m->running) {
        event *e = m->head;
        if (!e) { wait_m(m, &m->wake, 0); continue; }
        m->head = e->next;
        if (!m->head) m->tail = NULL;
        e->run(e->arg);
        free(e);
        pthread_cond_broadcast(&m->cond);
    }
    unlock_m(m);
    return NULL;
}

API pa_threaded_mainloop *pa_threaded_mainloop_new(void) {
    pa_threaded_mainloop *m = calloc(1, sizeof *m);
    pthread_mutexattr_t a;
    pthread_mutexattr_init(&a);
    pthread_mutexattr_settype(&a, PTHREAD_MUTEX_RECURSIVE);
    pthread_mutex_init(&m->lock, &a);
    pthread_cond_init(&m->cond, NULL);
    pthread_cond_init(&m->wake, NULL);
    the_loop = m;
    signal(SIGPIPE, SIG_IGN);
    return m;
}
API int pa_threaded_mainloop_start(pa_threaded_mainloop *m) {
    m->running = 1;
    return pthread_create(&m->thread, NULL, loop_main, m) ? -1 : 0;
}
API void pa_threaded_mainloop_stop(pa_threaded_mainloop *m) {
    lock_m(m);
    int was = m->running;
    m->running = 0;
    pthread_cond_signal(&m->wake);
    unlock_m(m);
    if (was) pthread_join(m->thread, NULL);
}
API void pa_threaded_mainloop_free(pa_threaded_mainloop *m) {
    pa_threaded_mainloop_stop(m);
    while (m->head) { event *e = m->head; m->head = e->next; free(e); }
    if (the_loop == m) the_loop = NULL;
    free(m);
}
API void pa_threaded_mainloop_lock(pa_threaded_mainloop *m) { lock_m(m); }
API void pa_threaded_mainloop_unlock(pa_threaded_mainloop *m) { unlock_m(m); }
API void pa_threaded_mainloop_wait(pa_threaded_mainloop *m) { wait_m(m, &m->cond, 0); }
API void pa_threaded_mainloop_signal(pa_threaded_mainloop *m, int accept) { (void) accept; pthread_cond_broadcast(&m->cond); }
API pa_mainloop_api *pa_threaded_mainloop_get_api(pa_threaded_mainloop *m) { the_api.userdata = m; return &the_api; }

/* ---------- Operation ---------- */

typedef struct { pa_operation *op; int kind; void *obj, *cb, *ud; } job;
enum { JOB_STREAM_OK, JOB_CONTEXT_OK, JOB_SINK_INPUT };

static void stream_free(pa_stream *s) { if (--s->refs == 0) { free(s->ring); free(s); } }
static void context_free(pa_context *c) { if (--c->refs == 0) free(c); }

API pa_operation_state_t pa_operation_get_state(const pa_operation *o) { return o->state; }
API void pa_operation_unref(pa_operation *o) { if (__atomic_sub_fetch(&o->refs, 1, __ATOMIC_ACQ_REL) == 0) free(o); }

static void run_job(void *arg) {
    job *j = arg;
    if (j->kind == JOB_STREAM_OK) {
        if (j->cb) ((pa_stream_success_cb_t) j->cb)(j->obj, 1, j->ud);
        stream_free(j->obj);
    } else {
        pa_context *c = j->obj;
        if (j->kind == JOB_CONTEXT_OK) {
            if (j->cb) ((pa_context_success_cb_t) j->cb)(c, 1, j->ud);
        } else if (j->cb) {
            pa_sink_input_info info;
            memset(&info, 0, sizeof info);
            info.name = "Loa Spotify"; info.driver = "loa"; info.resample_method = "none";
            info.index = 1;
            info.volume = c->volume; info.has_volume = 1; info.volume_writable = 1;
            info.channel_map.channels = 2;
            info.channel_map.map[0] = PA_CHANNEL_POSITION_FRONT_LEFT;
            info.channel_map.map[1] = PA_CHANNEL_POSITION_FRONT_RIGHT;
            if (c->stream) { info.sample_spec = c->stream->spec; info.corked = c->stream->corked; }
            ((pa_sink_input_info_cb_t) j->cb)(c, &info, 0, j->ud);
            ((pa_sink_input_info_cb_t) j->cb)(c, NULL, 1, j->ud);
        }
        context_free(c);
    }
    j->op->state = PA_OPERATION_DONE;
    pa_operation_unref(j->op);
    free(j);
}

static pa_operation *submit(int kind, void *obj, void *cb, void *ud) {
    pa_operation *o = calloc(1, sizeof *o);
    o->refs = 2; o->state = PA_OPERATION_RUNNING;
    job *j = calloc(1, sizeof *j);
    j->op = o; j->kind = kind; j->obj = obj; j->cb = cb; j->ud = ud;
    if (kind == JOB_STREAM_OK) ((pa_stream *) obj)->refs++; else ((pa_context *) obj)->refs++;
    post(run_job, j);
    return o;
}

/* ---------- Context ---------- */

API pa_proplist *pa_proplist_new(void) { return calloc(1, sizeof(pa_proplist)); }
API void pa_proplist_free(pa_proplist *p) { free(p); }
API int pa_proplist_sets(pa_proplist *p, const char *k, const char *v) { (void) p; (void) k; (void) v; return 0; }

API pa_context *pa_context_new(pa_mainloop_api *api, const char *name) {
    (void) name;
    pa_context *c = calloc(1, sizeof *c);
    c->m = api->userdata; c->refs = 1; c->state = PA_CONTEXT_UNCONNECTED;
    pa_cvolume_set(&c->volume, 2, PA_VOLUME_NORM);
    return c;
}
API pa_context *pa_context_new_with_proplist(pa_mainloop_api *api, const char *name, const pa_proplist *p) { (void) p; return pa_context_new(api, name); }
API void pa_context_unref(pa_context *c) { pa_threaded_mainloop *m = c->m; lock_m(m); context_free(c); unlock_m(m); }
API void pa_context_set_state_callback(pa_context *c, pa_context_notify_cb_t cb, void *ud) { c->state_cb = cb; c->state_ud = ud; }
API pa_context_state_t pa_context_get_state(const pa_context *c) { return c->state; }
API int pa_context_errno(const pa_context *c) { (void) c; return PA_OK; }

static void context_ready(void *arg) {
    pa_context *c = arg;
    static const pa_context_state_t steps[] = {PA_CONTEXT_AUTHORIZING, PA_CONTEXT_SETTING_NAME, PA_CONTEXT_READY};
    for (int i = 0; i < 3 && c->state != PA_CONTEXT_TERMINATED; i++) {
        c->state = steps[i];
        if (c->state_cb) c->state_cb(c, c->state_ud);
    }
    context_free(c);
}
API int pa_context_connect(pa_context *c, const char *server, pa_context_flags_t f, const pa_spawn_api *a) {
    (void) server; (void) f; (void) a;
    c->state = PA_CONTEXT_CONNECTING;
    c->refs++;
    post(context_ready, c);
    return 0;
}
API void pa_context_disconnect(pa_context *c) {
    c->state = PA_CONTEXT_TERMINATED;
    if (c->state_cb) c->state_cb(c, c->state_ud);
}
API void pa_context_set_subscribe_callback(pa_context *c, pa_context_subscribe_cb_t cb, void *ud) { c->sub_cb = cb; c->sub_ud = ud; }
API pa_operation *pa_context_subscribe(pa_context *c, pa_subscription_mask_t m, pa_context_success_cb_t cb, void *ud) { (void) m; return submit(JOB_CONTEXT_OK, c, cb, ud); }
API pa_operation *pa_context_get_sink_input_info(pa_context *c, uint32_t i, pa_sink_input_info_cb_t cb, void *ud) { (void) i; return submit(JOB_SINK_INPUT, c, cb, ud); }

static void volume_event(void *arg) {
    pa_context *c = arg;
    if (c->sub_cb) c->sub_cb(c, PA_SUBSCRIPTION_EVENT_SINK_INPUT | PA_SUBSCRIPTION_EVENT_CHANGE, 1, c->sub_ud);
    context_free(c);
}
API pa_operation *pa_context_set_sink_input_volume(pa_context *c, uint32_t i, const pa_cvolume *v, pa_context_success_cb_t cb, void *ud) {
    (void) i;
    c->volume = *v; /* the app sets the real volume over WebSocket (volume-passthrough) */
    pa_operation *o = submit(JOB_CONTEXT_OK, c, cb, ud);
    c->refs++;
    post(volume_event, c);
    return o;
}

/* ---------- Stream ---------- */

static size_t frame_size(const pa_sample_spec *s) {
    size_t b;
    switch (s->format) {
        case PA_SAMPLE_U8: b = 1; break;
        case PA_SAMPLE_S16LE: b = 2; break;
        case PA_SAMPLE_S24LE: b = 3; break;
        default: b = 4; break; /* FLOAT32LE, S32LE, S24_32LE */
    }
    return b * s->channels;
}

static int16_t clip(float v) { v *= 32767.f; return v > 32767.f ? 32767 : v < -32768.f ? -32768 : (int16_t) (v < 0 ? v - .5f : v + .5f); }

static int16_t sample(const uint8_t *p, pa_sample_format_t f) {
    switch (f) {
        case PA_SAMPLE_U8: return (int16_t) ((p[0] - 128) * 256);
        case PA_SAMPLE_S16LE: return (int16_t) (p[0] | p[1] << 8);
        case PA_SAMPLE_S24LE: return (int16_t) (p[1] | p[2] << 8);
        case PA_SAMPLE_S24_32LE: return (int16_t) (p[1] | p[2] << 8);
        case PA_SAMPLE_S32LE: return (int16_t) (p[2] | p[3] << 8);
        default: { float v; memcpy(&v, p, 4); return clip(v); }
    }
}

static void to_s16(int16_t *out, const uint8_t *in, size_t frames, const pa_sample_spec *s) {
    size_t fs = frame_size(s), one = fs / s->channels;
    for (size_t i = 0; i < frames; i++, in += fs) {
        out[2 * i] = sample(in, s->format);
        out[2 * i + 1] = s->channels > 1 ? sample(in + one, s->format) : out[2 * i];
    }
}

static void do_started(void *arg) { pa_stream *s = arg; if (s->started_cb && s->state == PA_STREAM_READY) s->started_cb(s, s->started_ud); stream_free(s); }
static void do_underflow(void *arg) { pa_stream *s = arg; if (s->underflow_cb && s->state == PA_STREAM_READY) s->underflow_cb(s, s->underflow_ud); stream_free(s); }

static void *stream_main(void *arg) {
    pa_stream *s = arg;
    pa_threaded_mainloop *m = s->c->m;
    size_t fs = frame_size(&s->spec), chunk = (s->spec.rate / 100) * fs; /* 10 ms */
    uint8_t *raw = malloc(chunk);
    int16_t *pcm = malloc(chunk / fs * 4);
    lock_m(m);
    while (!s->quit) {
        if (s->corked || s->fill < fs || (!s->playing && s->fill < s->prebuf)) {
            if (!s->corked && s->playing && s->fill < fs) {
                s->playing = 0;
                s->refs++;
                post(do_underflow, s);
            }
            wait_m(m, &s->data, 0);
            continue;
        }
        if (!s->playing) { s->playing = 1; s->refs++; post(do_started, s); }
        size_t n = s->fill < chunk ? s->fill - s->fill % fs : chunk;
        size_t first = s->size - s->rd;
        if (first > n) first = n;
        memcpy(raw, s->ring + s->rd, first);
        memcpy(raw + first, s->ring, n - first);
        s->rd = (s->rd + n) % s->size;
        s->fill -= n;
        unsigned g = s->generation;
        unlock_m(m);
        to_s16(pcm, raw, n / fs, &s->spec);
        packet(2, pcm, (uint32_t) (n / fs * 4)); /* blocks here when the speaker is behind: keeps the timing right */
        lock_m(m);
        if (g == s->generation) s->read_index += (int64_t) n;
        if (s->read_index >= s->next_report) {
            LOG("buffered %zu ms", s->fill * 1000 / (fs * s->spec.rate));
            s->next_report = s->read_index + (int64_t) (fs * s->spec.rate) * 30;
        }
        pthread_cond_broadcast(&s->c->m->cond);
    }
    unlock_m(m);
    free(raw);
    free(pcm);
    return NULL;
}

API pa_stream *pa_stream_new_with_proplist(pa_context *c, const char *name, const pa_sample_spec *ss, const pa_channel_map *map, pa_proplist *p) {
    (void) name; (void) map; (void) p;
    pa_stream *s = calloc(1, sizeof *s);
    s->c = c; s->refs = 1; s->spec = *ss; s->state = PA_STREAM_UNCONNECTED;
    c->refs++;
    pthread_cond_init(&s->data, NULL);
    return s;
}
API pa_stream *pa_stream_new(pa_context *c, const char *name, const pa_sample_spec *ss, const pa_channel_map *map) { return pa_stream_new_with_proplist(c, name, ss, map, NULL); }
API void pa_stream_set_state_callback(pa_stream *s, pa_stream_notify_cb_t cb, void *ud) { s->state_cb = cb; s->state_ud = ud; }
API void pa_stream_set_started_callback(pa_stream *s, pa_stream_notify_cb_t cb, void *ud) { s->started_cb = cb; s->started_ud = ud; }
API void pa_stream_set_underflow_callback(pa_stream *s, pa_stream_notify_cb_t cb, void *ud) { s->underflow_cb = cb; s->underflow_ud = ud; }
API pa_stream_state_t pa_stream_get_state(const pa_stream *s) { return s->state; }
API uint32_t pa_stream_get_index(const pa_stream *s) { (void) s; return 1; }
API int pa_stream_is_corked(const pa_stream *s) { return s->corked; }

static void stream_ready(void *arg) {
    pa_stream *s = arg;
    if (s->state == PA_STREAM_CREATING) {
        s->state = PA_STREAM_READY;
        if (s->state_cb) s->state_cb(s, s->state_ud);
    }
    stream_free(s);
}

API int pa_stream_connect_playback(pa_stream *s, const char *dev, const pa_buffer_attr *a, pa_stream_flags_t flags, const pa_cvolume *v, pa_stream *sync) {
    (void) dev; (void) sync;
    size_t fs = frame_size(&s->spec), second = fs * s->spec.rate;
    size_t want = a && a->tlength != (uint32_t) -1 ? a->tlength : second / 4;
    if (want < second / 20) want = second / 20;
    if (want > second * 4) want = second * 4;
    s->size = s->target = want - want % fs;
    s->prebuf = a && a->prebuf != (uint32_t) -1 ? a->prebuf : s->size / 2;
    if (s->prebuf > s->size / 2) s->prebuf = s->size / 2;
    s->ring = calloc(1, s->size);
    s->corked = (flags & PA_STREAM_START_CORKED) != 0;
    if (v) s->c->volume = *v;
    LOG("open: %u Hz, %u ch, format %d, buffer %zu ms", s->spec.rate, s->spec.channels, s->spec.format, s->size * 1000 / second);
    uint32_t rate = s->spec.rate;
    packet(1, &rate, 4);
    packet(s->corked ? 3 : 4, NULL, 0);
    s->state = PA_STREAM_CREATING;
    s->c->stream = s;
    s->thread_on = pthread_create(&s->thread, NULL, stream_main, s) == 0;
    if (!s->thread_on) return -1;
    s->refs++;
    post(stream_ready, s);
    return 0;
}

API int pa_stream_disconnect(pa_stream *s) {
    pa_threaded_mainloop *m = s->c->m;
    lock_m(m);
    int on = s->thread_on;
    s->thread_on = 0;
    s->quit = 1;
    s->state = PA_STREAM_TERMINATED;
    if (s->c->stream == s) s->c->stream = NULL;
    pthread_cond_broadcast(&s->data);
    if (on) pthread_detach(s->thread);
    unlock_m(m);
    packet(5, NULL, 0);
    if (s->state_cb) s->state_cb(s, s->state_ud);
    return 0;
}
API void pa_stream_unref(pa_stream *s) {
    pa_threaded_mainloop *m = s->c->m;
    lock_m(m);
    stream_free(s);
    unlock_m(m);
}

API size_t pa_stream_writable_size(const pa_stream *s) {
    lock_m(s->c->m);
    size_t n = s->state == PA_STREAM_READY && s->fill < s->target ? s->target - s->fill : 0;
    unlock_m(s->c->m);
    return n;
}
API int pa_stream_write(pa_stream *s, const void *data, size_t n, pa_free_cb_t free_cb, int64_t off, pa_seek_mode_t seek) {
    (void) off; (void) seek;
    lock_m(s->c->m);
    /* Last guard: never let audio pile up more than 0.5 s past the position Soloist reports. */
    size_t second = frame_size(&s->spec) * s->spec.rate;
    for (int i = 0; i < 100 && !s->corked && s->playing && s->fill > s->target + second / 2; i++) wait_m(s->c->m, &s->c->m->cond, 20);
    size_t room = s->size - s->fill, k = n;
    if (k > room) { /* overfull: grow the storage instead of losing audio, but keep target unchanged */
        size_t bigger = s->fill + n;
        uint8_t *r = malloc(bigger);
        size_t first = s->size - s->rd;
        if (first > s->fill) first = s->fill;
        memcpy(r, s->ring + s->rd, first);
        memcpy(r + first, s->ring, s->fill - first);
        free(s->ring);
        s->ring = r; s->size = bigger; s->rd = 0;
    }
    size_t w = (s->rd + s->fill) % s->size, first = s->size - w;
    if (first > k) first = k;
    memcpy(s->ring + w, data, first);
    memcpy(s->ring, (const uint8_t *) data + first, k - first);
    s->fill += k;
    s->write_index += (int64_t) k;
    pthread_cond_broadcast(&s->data);
    unlock_m(s->c->m);
    if (free_cb) free_cb((void *) data);
    return 0;
}

API pa_operation *pa_stream_cork(pa_stream *s, int b, pa_stream_success_cb_t cb, void *ud) {
    lock_m(s->c->m);
    int change = s->corked != !!b;
    s->corked = !!b;
    pthread_cond_broadcast(&s->data);
    unlock_m(s->c->m);
    if (change) packet(b ? 3 : 4, NULL, 0);
    return submit(JOB_STREAM_OK, s, cb, ud);
}
API pa_operation *pa_stream_flush(pa_stream *s, pa_stream_success_cb_t cb, void *ud) {
    lock_m(s->c->m);
    s->fill = 0; s->rd = 0; s->generation++;
    s->read_index = s->write_index;
    s->playing = 0;
    unlock_m(s->c->m);
    packet(5, NULL, 0);
    return submit(JOB_STREAM_OK, s, cb, ud);
}
API pa_operation *pa_stream_update_timing_info(pa_stream *s, pa_stream_success_cb_t cb, void *ud) { return submit(JOB_STREAM_OK, s, cb, ud); }
API const pa_timing_info *pa_stream_get_timing_info(pa_stream *s) {
    lock_m(s->c->m);
    pa_timing_info *t = &s->timing;
    memset(t, 0, sizeof *t);
    pa_gettimeofday(&t->timestamp);
    t->synchronized_clocks = 1;
    t->playing = s->playing && !s->corked;
    t->write_index = s->write_index;
    t->read_index = s->read_index;
    const char *lag = getenv("LOA_LATENCY_US"); /* FIFO + AudioTrack buffer */
    t->sink_usec = t->configured_sink_usec = lag ? (pa_usec_t) atoll(lag) : 300000;
    t->since_underrun = 0;
    unlock_m(s->c->m);
    return t;
}

/* ---------- Utilities ---------- */

API pa_cvolume *pa_cvolume_set(pa_cvolume *a, unsigned ch, pa_volume_t v) {
    a->channels = (uint8_t) ch;
    for (unsigned i = 0; i < ch && i < PA_CHANNELS_MAX; i++) a->values[i] = v;
    return a;
}
API pa_volume_t pa_cvolume_avg(const pa_cvolume *a) {
    uint64_t sum = 0;
    for (unsigned i = 0; i < a->channels; i++) sum += a->values[i];
    return a->channels ? (pa_volume_t) (sum / a->channels) : PA_VOLUME_NORM;
}
API struct timeval *pa_gettimeofday(struct timeval *tv) {
    struct timespec ts;
    clock_gettime(CLOCK_REALTIME, &ts);
    tv->tv_sec = ts.tv_sec; tv->tv_usec = ts.tv_nsec / 1000;
    return tv;
}
API pa_usec_t pa_timeval_diff(const struct timeval *a, const struct timeval *b) {
    int64_t d = ((int64_t) a->tv_sec - b->tv_sec) * 1000000 + a->tv_usec - b->tv_usec;
    return (pa_usec_t) (d < 0 ? -d : d);
}
API size_t pa_usec_to_bytes(pa_usec_t t, const pa_sample_spec *s) { return (size_t) (t * s->rate / 1000000ULL) * frame_size(s); }
API const char *pa_strerror(int e) { return e == PA_OK ? "OK" : "Error"; }
