// الشبكة الوهمية بتاعة معمل «السرب» (problems.md #132): خادم له عناوين كتير ⇄ موبايل على خط بيت.
//   الخادم ← [سقف كل عنوان لوحده] ← [فقد] ← [بوابة الشركة: زحمة مع غيرنا] ← [خط البيت] ← [المشوار] ← الموبايل
// كل حتة طابور بسعة وسرعة (اللي مالوش مكان بيترمي)، زي راوتر حقيقي. التشغيل من run.py بس.
#define _GNU_SOURCE
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <fcntl.h>
#include <unistd.h>
#include <sched.h>
#include <poll.h>
#include <time.h>
#include <stdint.h>
#include <net/if.h>
#include <linux/if_tun.h>
#include <sys/ioctl.h>
typedef struct {double rate,maxq,free;} Q; // bytes/s, s
typedef struct {double t; int st,len,dir; uint8_t *b;} Ev;
static Ev *h; static int n,cap;
static void push(Ev e){ if(n==cap){cap=cap?cap*2:4096;h=realloc(h,cap*sizeof*h);} int i=n++; while(i&&h[(i-1)/2].t>e.t){h[i]=h[(i-1)/2];i=(i-1)/2;} h[i]=e; }
static Ev pop(){ Ev r=h[0],e=h[--n]; int i=0; for(;;){int c=2*i+1; if(c>=n)break; if(c+1<n&&h[c+1].t<h[c].t)c++; if(h[c].t>=e.t)break; h[i]=h[c]; i=c;} h[i]=e; return r; }
static double now(){struct timespec t;clock_gettime(CLOCK_MONOTONIC,&t);return t.tv_sec+t.tv_nsec*1e-9;}
static int tun(const char*ns){ char p[99]; snprintf(p,99,"/run/netns/%s",ns); int f=open(p,O_RDONLY); if(f<0||setns(f,CLONE_NEWNET)){perror("ns");exit(1);} int d=open("/dev/net/tun",O_RDWR|O_NONBLOCK); struct ifreq r={0}; strcpy(r.ifr_name,"tun0"); r.ifr_flags=IFF_TUN|IFF_NO_PI; if(ioctl(d,TUNSETIFF,&r)){perror("tun");exit(1);} close(f); return d; }
static int pass(Q*q,int len,double t,double*out){ if(q->rate<=0){*out=t;return 1;} double s=q->free>t?q->free:t; if(s-t>q->maxq)return 0; q->free=s+len/q->rate; *out=q->free; return 1; }
int main(int c,char**v){ // line_down line_up(Mbps) lineq(ms) oneway(ms) loss gw(Mbps) seed rates...
  double M=125000; Q down={atof(v[1])*M,atof(v[3])/1e3,0},up={atof(v[2])*M,atof(v[3])/1e3,0}; double ow=atof(v[4])/1e3,loss=atof(v[5]); Q gw={atof(v[6])*M,.1,0}; srand48(atoi(v[7]));
  Q a[256]={0}; for(int i=8;i<c;i++){a[i-7].rate=atof(v[i])*M;a[i-7].maxq=.2;}
  int P=tun(getenv("NP")),S=tun(getenv("NS")); puts("UP");fflush(stdout); uint8_t b[2048];
  for(;;){ double t=now(); struct pollfd f[2]={{P,POLLIN},{S,POLLIN}}; double w=n?h[0].t-t:.1; if(w<0)w=0; struct timespec ts={(time_t)w,(long)((w-(time_t)w)*1e9)}; ppoll(f,2,&ts,0); 
    for(int d=0;d<2;d++) for(int k=0;k<64;k++){ int l=read(f[d].fd,b,2048); if(l<20)break; if(b[0]>>4!=4)continue; Ev e={now(),0,l,d,malloc(l)}; memcpy(e.b,b,l); push(e);} 
    t=now(); while(n&&h[0].t<=t){ Ev e=pop(); double o=e.t; int ok=1; int me=e.b[19]==2, meu=e.b[15]==2;
      if(e.dir==0){ if(e.st==0){ if(meu)ok=pass(&up,e.len,e.t,&o); e.st=9; o+=ow; } else { if(write(S,e.b,e.len)<0){} free(e.b); continue; } }
      else switch(e.st){ case 0: ok=pass(&a[e.b[15]],e.len,e.t,&o); if(ok&&loss>0&&drand48()<loss)ok=0; e.st=1; break;
        case 1: ok=pass(&gw,e.len,e.t,&o); e.st=2; break; case 2: if(me)ok=pass(&down,e.len,e.t,&o); e.st=9; o+=ow; break;
        default: if(write(P,e.b,e.len)<0){} free(e.b); continue; }
      if(!ok){free(e.b);continue;} e.t=o; push(e);} } }
