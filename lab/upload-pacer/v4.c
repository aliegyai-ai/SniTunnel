// المعمل بس: كيرنل الحاوية من غير IPv6، وhev بيفتح مقابس v6 دايماً
#define _GNU_SOURCE
#include <dlfcn.h>
#include <netinet/in.h>
#include <string.h>
#include <sys/socket.h>
int socket(int d,int t,int p){static int(*r)(int,int,int);if(!r)r=dlsym(RTLD_NEXT,"socket");return r(d==AF_INET6?AF_INET:d,t,p);}
static const struct sockaddr*fix(const struct sockaddr*a,socklen_t*l,struct sockaddr_in*o){if(a&&a->sa_family==AF_INET6){const struct sockaddr_in6*s=(void*)a;memset(o,0,sizeof*o);o->sin_family=AF_INET;o->sin_port=s->sin6_port;memcpy(&o->sin_addr,s->sin6_addr.s6_addr+12,4);*l=sizeof*o;return(void*)o;}return a;}
int connect(int f,const struct sockaddr*a,socklen_t l){static int(*r)(int,const struct sockaddr*,socklen_t);if(!r)r=dlsym(RTLD_NEXT,"connect");struct sockaddr_in o;a=fix(a,&l,&o);return r(f,a,l);}
int bind(int f,const struct sockaddr*a,socklen_t l){static int(*r)(int,const struct sockaddr*,socklen_t);if(!r)r=dlsym(RTLD_NEXT,"bind");struct sockaddr_in o;a=fix(a,&l,&o);return r(f,a,l);}
int setsockopt(int f,int lv,int n,const void*v,socklen_t l){static int(*r)(int,int,int,const void*,socklen_t);if(!r)r=dlsym(RTLD_NEXT,"setsockopt");return lv==IPPROTO_IPV6?0:r(f,lv,n,v,l);}
