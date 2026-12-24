#include <netdb.h>
#include <stdio.h>
#include <arpa/inet.h>
#include <ifaddrs.h>
int main(){struct addrinfo h={.ai_family=AF_INET,.ai_socktype=SOCK_STREAM},*r;int e=getaddrinfo("apresolve.spotify.com","443",&h,&r);char b[64]="";if(!e)inet_ntop(AF_INET,&((struct sockaddr_in*)r->ai_addr)->sin_addr,b,64);printf("dns %s %s\n",e?gai_strerror(e):"ok",b);struct ifaddrs*i;printf("ifaddrs %d\n",getifaddrs(&i));}
