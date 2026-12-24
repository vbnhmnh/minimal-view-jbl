#include <pulse/pulseaudio.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>
#include <time.h>
static pa_threaded_mainloop*m; static void sig(pa_context*c,void*u){pa_threaded_mainloop_signal(m,0);} static void ss(pa_stream*s,void*u){pa_threaded_mainloop_signal(m,0);}
static double now(){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
int main(int c_,char**v){ int mode=atoi(v[1]); m=pa_threaded_mainloop_new(); pa_context*c=pa_context_new(pa_threaded_mainloop_get_api(m),"x"); pa_context_set_state_callback(c,sig,0); pa_threaded_mainloop_start(m); pa_threaded_mainloop_lock(m); pa_context_connect(c,0,0,0); while(pa_context_get_state(c)!=PA_CONTEXT_READY)pa_threaded_mainloop_wait(m);
 pa_sample_spec sp={PA_SAMPLE_FLOAT32LE,44100,2}; pa_stream*s=pa_stream_new(c,"p",&sp,0); pa_stream_set_state_callback(s,ss,0); pa_buffer_attr a={-1,88200,-1,-1,-1}; pa_stream_connect_playback(s,0,&a,0,0,0); while(pa_stream_get_state(s)!=PA_STREAM_READY)pa_threaded_mainloop_wait(m);
 static char b[14112]; double t0=now(); long w=0; while(now()-t0<12){ size_t r=pa_stream_writable_size(s); if(mode==1?1:r>0){pa_stream_write(s,b,sizeof b,0,0,PA_SEEK_RELATIVE);w+=sizeof b;} pa_threaded_mainloop_unlock(m); usleep(mode==1?20000:10000); pa_threaded_mainloop_lock(m);} const pa_timing_info*t=pa_stream_get_timing_info(s);
 printf("mode %d: 12s that, day %.1fs nhac, dang don %.2fs\n",mode,w/352800.0,(t->write_index-t->read_index)/352800.0); fflush(stdout);_exit(0);}
