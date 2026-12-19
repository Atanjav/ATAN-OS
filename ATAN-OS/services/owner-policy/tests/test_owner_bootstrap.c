#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include "owner_bootstrap.h"
static int setup_allowed=1, owner_exists=0, store_calls=0;
static uint64_t stored_credential=0u;
static int verify_setup(const uint8_t *token,uint32_t size){return setup_allowed==1 && token!=0 && size==4u && memcmp(token,"ONCE",4u)==0;}
static int create_owner_if_absent(void *context,const char *name,uint64_t credential,uint64_t *id_out){
 (void)context; store_calls++;
 if(owner_exists || name==0 || credential==0u || id_out==0) return 0;
 owner_exists=1; stored_credential=credential; *id_out=42u; return 1;
}
static void reset_mock(void){setup_allowed=1;owner_exists=0;stored_credential=0u;store_calls=0;}
int main(void){
 const atan_owner_bootstrap_ops_t ops={verify_setup,0,create_owner_if_absent};
 const uint8_t token[]={'O','N','C','E'}; uint64_t owner_id=0u;
 reset_mock();
 assert(atan_owner_create_first(&ops,token,sizeof(token),77u,&owner_id)==ATAN_BOOTSTRAP_OK);
 assert(owner_id==42u && owner_exists==1 && stored_credential==77u && store_calls==1);
 owner_id=0u;
 assert(atan_owner_create_first(&ops,token,sizeof(token),88u,&owner_id)==ATAN_BOOTSTRAP_ALREADY_PROVISIONED);
 assert(owner_id==0u && stored_credential==77u);
 reset_mock(); setup_allowed=0;
 assert(atan_owner_create_first(&ops,token,sizeof(token),77u,&owner_id)==ATAN_BOOTSTRAP_NOT_AUTHORIZED && store_calls==0);
 reset_mock();
 assert(atan_owner_create_first(&ops,token,sizeof(token),0u,&owner_id)==ATAN_BOOTSTRAP_INVALID_INPUT);
 assert(atan_owner_create_first(0,token,sizeof(token),77u,&owner_id)==ATAN_BOOTSTRAP_INVALID_INPUT);
 puts("owner bootstrap tests: PASS"); return 0;
}
