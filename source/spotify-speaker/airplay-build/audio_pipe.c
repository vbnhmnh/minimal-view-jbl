/* Output for the JBL speaker (replaces the stock "pipe" backend): sends s16le stereo 44100 PCM over a FIFO to the
 * Android app using the 'LS' packets of pulse_shim.c, and reads the real playback position the app writes to an mmap
 * file so Shairport Sync stays in time. This part is under the Shairport Sync license. */
#include "audio.h"
#include "common.h"
#include <errno.h>
#include <fcntl.h>
#include <pthread.h>
#include <signal.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include <sys/mman.h>
#include <time.h>
#include <unistd.h>

#define RATE 44100

struct clock_page { /* written by the app, read-only here */
  volatile uint32_t seq;   /* odd = being written */
  volatile uint32_t epoch; /* stream open count */
  volatile int64_t played; /* frames played since the stream was opened */
  volatile int64_t nanos;  /* CLOCK_MONOTONIC at that moment */
};

static int fifo = -1;
static struct clock_page *page;
static uint32_t epoch;
static int opened;
static int64_t written;

static int send_all(const void *data, size_t n) {
  const uint8_t *p = data;
  while (n) {
    ssize_t k = write(fifo, p, n);
    if (k < 0 && errno == EINTR)
      continue;
    if (k <= 0) {
      warn("audio fifo: %s", strerror(errno));
      close(fifo);
      fifo = -1;
      return -1;
    }
    p += k;
    n -= (size_t)k;
  }
  return 0;
}

static int packet(uint8_t type, const void *data, uint32_t len) {
  uint8_t h[8] = {'L', 'S', type, 0, len & 255, (len >> 8) & 255, (len >> 16) & 255, len >> 24};
  if (fifo < 0) {
    const char *path = getenv("LOA_AUDIO_FIFO");
    if (path)
      fifo = open(path, O_WRONLY | O_CLOEXEC);
    if (fifo < 0)
      return -1;
    fcntl(fifo, 1031 /* F_SETPIPE_SZ */, 16384);
  }
  if (send_all(h, 8))
    return -1;
  return len ? send_all(data, len) : 0;
}

static void open_stream(void) {
  uint32_t d[2] = {RATE, ++epoch};
  written = 0;
  opened = packet(1, d, 8) == 0 && packet(4, NULL, 0) == 0;
}

static int play(void *buf, int samples, __attribute__((unused)) int sample_type,
                __attribute__((unused)) uint32_t timestamp,
                __attribute__((unused)) uint64_t playtime) {
  if (!opened)
    open_stream();
  if (packet(2, buf, (uint32_t)samples * 4) == 0)
    written += samples;
  return 0;
}

/* Frames still between here and the speaker cone. */
static int delay(long *out) {
  *out = 0;
  if (!opened)
    return 0;
  int64_t played = 0, nanos = 0;
  int ok = 0;
  for (int i = 0; page && i < 20 && !ok; i++) {
    uint32_t a = __atomic_load_n(&page->seq, __ATOMIC_ACQUIRE);
    uint32_t e = page->epoch;
    played = page->played;
    nanos = page->nanos;
    __atomic_thread_fence(__ATOMIC_ACQUIRE);
    if (!(a & 1) && a == page->seq) {
      if (e != epoch)
        break; /* the app has not opened the new stream yet: nothing played */
      ok = 1;
    }
  }
  if (ok && nanos) {
    struct timespec t;
    clock_gettime(CLOCK_MONOTONIC, &t);
    int64_t gone = (int64_t)t.tv_sec * 1000000000 + t.tv_nsec - nanos;
    if (gone > 0 && gone < 1000000000)
      played += gone * RATE / 1000000000;
  }
  int64_t left = written - played;
  *out = left > 0 ? (long)left : 0;
  return 0;
}

static void drop(void) {
  if (opened)
    packet(5, NULL, 0);
  opened = 0; /* the next playback opens a new stream and counts from 0 */
}

/* Exit if the Android app dies suddenly, otherwise port 5000 stays taken forever. */
static void *watch_parent(void *arg) {
  pid_t parent = (pid_t)(intptr_t)arg;
  while (getppid() == parent)
    sleep(2);
  _exit(0);
}

static int init(__attribute__((unused)) int argc, __attribute__((unused)) char **argv) {
  signal(SIGPIPE, SIG_IGN);
  pthread_t w;
  if (getenv("LOA_AUDIO_FIFO") && pthread_create(&w, NULL, watch_parent, (void *)(intptr_t)getppid()) == 0)
    pthread_detach(w);
  config.audio_backend_buffer_desired_length = 0.25;
  config.audio_backend_latency_offset = 0;
  parse_audio_options("pipe", (1 << SPS_FORMAT_S16_LE), (1 << SPS_RATE_44100), (1 << 2));
  const char *path = getenv("LOA_AUDIO_CLOCK");
  int fd = path ? open(path, O_RDONLY | O_CLOEXEC) : -1;
  if (fd >= 0) {
    void *m = mmap(NULL, 4096, PROT_READ, MAP_SHARED, fd, 0);
    if (m != MAP_FAILED)
      page = m;
    close(fd);
  }
  if (!page)
    warn("no audio clock");
  epoch = (uint32_t)time(NULL);
  return 0;
}

static int32_t get_configuration(unsigned int channels, unsigned int rate, unsigned int format) {
  return search_for_suitable_configuration(channels, rate, format, NULL);
}
static int configure(__attribute__((unused)) int32_t f, __attribute__((unused)) char **map) { return 0; }

audio_output audio_pipe = {.name = "pipe",
                           .init = &init,
                           .get_configuration = &get_configuration,
                           .configure = &configure,
                           .play = &play,
                           .stop = &drop,
                           .flush = &drop,
                           .delay = &delay};
