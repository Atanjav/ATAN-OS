#define _GNU_SOURCE
#include "owner_store_posix.h"
#include <assert.h>
#include <stdio.h>
#include <stdlib.h>
#include <sys/stat.h>
#include <unistd.h>
int main(void){
 char dir[]="/tmp/atan-owner-store-XXXXXX";char path[512];atan_owner_posix_store_t store;
 uint64_t owner=0u,handle=0u,created=0u;struct stat st;
 assert(mkdtemp(dir)!=NULL);assert(snprintf(path,sizeof(path),"%s/owner.record",dir)>0);store.record_path=path;
 assert(atan_owner_posix_create_if_absent(&store,ATAN_OWNER_DISPLAY_NAME_UTF8,0x12345678u,&created)==1&&created==1u);
 assert(atan_owner_posix_load(&store,&owner,&handle)==1&&owner==1u&&handle==0x12345678u);
 assert(stat(path,&st)==0&&(st.st_mode&077u)==0u);
 created=99u;assert(atan_owner_posix_create_if_absent(&store,ATAN_OWNER_DISPLAY_NAME_UTF8,0x87654321u,&created)==0&&created==0u);
 assert(atan_owner_posix_load(&store,&owner,&handle)==1&&handle==0x12345678u);
 assert(unlink(path)==0);assert(rmdir(dir)==0);puts("owner POSIX persistence tests: PASS");return 0;
}
