#include <dlfcn.h>
#include <pulse/pulseaudio.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <math.h>
#include <unistd.h>
#include <time.h>
static pa_threaded_mainloop*m; static int started,under;
static void sig(pa_context*c,void*u){pa_threaded_mainloop_signal(m,0);} static void ss(pa_stream*s,void*u){pa_threaded_mainloop_signal(m,0);}
static void st(pa_stream*s,void*u){started++;} static void uf(pa_stream*s,void*u){under++;} static void ok(pa_stream*s,int k,void*u){pa_threaded_mainloop_signal(m,0);}
static void w(pa_operation*o){while(pa_operation_get_state(o)==PA_OPERATION_RUNNING)pa_threaded_mainloop_wait(m);pa_operation_unref(o);}
static double now(){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec/1e9;}
int main(){ m=pa_threaded_mainloop_new(); pa_context*c=pa_context_new(pa_threaded_mainloop_get_api(m),"x"); pa_context_set_state_callback(c,sig,0);
 pa_threaded_mainloop_start(m); pa_threaded_mainloop_lock(m); pa_context_connect(c,0,0,0); while(pa_context_get_state(c)!=PA_CONTEXT_READY)pa_threaded_mainloop_wait(m);
 pa_sample_spec sp={PA_SAMPLE_FLOAT32LE,44100,2}; pa_stream*s=pa_stream_new(c,"p",&sp,0); pa_stream_set_state_callback(s,ss,0); pa_stream_set_started_callback(s,st,0); pa_stream_set_underflow_callback(s,uf,0);
 pa_buffer_attr a={-1,44100*8/5,-1,-1,-1}; pa_stream_connect_playback(s,0,&a,PA_STREAM_START_CORKED,0,0); while(pa_stream_get_state(s)!=PA_STREAM_READY)pa_threaded_mainloop_wait(m);
 w(pa_stream_cork(s,0,ok,0)); long n=0,total=44100*2; double t0=now(); float b[882];
 while(n<total){ size_t r=pa_stream_writable_size(s); if(r<sizeof b){pa_threaded_mainloop_unlock(m);usleep(3000);pa_threaded_mainloop_lock(m);continue;} for(int i=0;i<441;i++){b[2*i]=b[2*i+1]=0.5f*sinf((n+i)*6.2831853f*440/44100);} pa_stream_write(s,b,sizeof b,0,0,PA_SEEK_RELATIVE); n+=441; }
 w(pa_stream_update_timing_info(s,ok,0)); const pa_timing_info*t=pa_stream_get_timing_info(s); printf("ghi 2s trong %.2fs w=%lld r=%lld\n",now()-t0,(long long)t->write_index,(long long)t->read_index);
 pa_threaded_mainloop_unlock(m); sleep(1); pa_threaded_mainloop_lock(m); printf("started=%d underflow=%d\n",started,under); w(pa_stream_flush(s,ok,0)); w(pa_stream_cork(s,1,ok,0)); pa_stream_disconnect(s); pa_stream_unref(s); pa_context_disconnect(c); pa_context_unref(c); pa_threaded_mainloop_unlock(m); pa_threaded_mainloop_stop(m); pa_threaded_mainloop_free(m); puts("xong"); return 0; }
