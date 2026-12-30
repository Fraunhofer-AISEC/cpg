#include <stdio.h>

char key[16]; // 0x1b1c0
/* WARNING: Unknown calling convention -- yet parameter storage is locked */
/* derive_secret_key() */

undefined8 derive_secret_key(void)

{
  int iVar1;
  undefined8 uVar2;
  long in_FS_OFFSET;
  int local_3d0;
  undefined8 local_3c8;
  undefined8 local_3c0;
  undefined2 local_2c6;
  undefined2 local_2c4;
  undefined2 local_218;
  undefined2 local_216;
  undefined2 local_214;
  undefined8 local_210;
  undefined8 local_208;
  undefined8 local_200;
  undefined8 local_1f8;
  undefined8 local_1f0;
  undefined8 local_1e8;
  undefined8 local_1e0;
  undefined8 local_1d8;
  undefined4 local_1d0;
  undefined2 local_1cc;
  long local_10;
  
  local_10 = *(long *)(in_FS_OFFSET + 0x28);
  memset(&local_218,0,0x200);
  iVar1 = sgx_create_report(0,0,&local_3c8);
  if (iVar1 == 0) {
    local_218 = 4;
    local_216 = 2;
    local_210 = local_3c8;
    local_208 = local_3c0;
    local_214 = local_2c6;
    local_200 = 0xff0000000000000b;
    local_1f8 = 0;
    local_1d0 = 0xf0000000;
    local_1cc = local_2c4;
    local_1f0 = key_id;
    local_1e8 = DAT_0011b1e8;
    local_1e0 = DAT_0011b1f0;
    local_1d8 = DAT_0011b1f8;
    iVar1 = sgx_get_key(&local_218,&key);
    if ( iVar1 == 0 ) {
      printf("[DEBUG] Fetched key: ");
      for (local_3d0 = 0; local_3d0 < 0x10; local_3d0 = local_3d0 + 1) {
        printf("%02x",(ulong)*(byte *)((long)&key + (long)local_3d0));
      }
      printf("\n");
      uVar2 = 0;
    }
    else {
      printf("Failed to fetch key");
      uVar2 = 0xffffffff;
    }
  }
  else {
    uVar2 = 0xffffffff;
  }
  if (local_10 != *(long *)(in_FS_OFFSET + 0x28)) {
                    /* WARNING: Subroutine does not return */
    __stack_chk_fail();
  }
  return uVar2;
}

void ecall_key_to_out2(void *outptr,int i,void *ucptr)
{
  undefined8 uVar1;
  void *ucptr_local;
  int i_local;
  void *outptr_local;
  
  if (key[0] == '\0') {
    derive_secret_key();
  }
  uVar1 = key._8_8_;
  *(ulong *)outptr = CONCAT71(key._1_7_,key[0]);
  *(undefined8 *)((long)outptr + 8) = uVar1;
  return;
}

sgx_status_t sgx_ecall_key_to_out2(void *pms)
{
  int iVar1;
  void *pms_local;
  sgx_status_t status;
  void *_in_outptr;
  void *_in_ucptr;
  ms_ecall_key_to_out_t *ms;
  void *_tmp_outptr;
  size_t _len_outptr;
  void *_tmp_ucptr;
  size_t _len_ucptr;
  ms_ecall_key_to_out_t __in_ms;
  
  if ((pms == (void *)0x0) || (iVar1 = sgx_is_outside_enclave(pms,0x18), iVar1 == 0)) {
    return SGX_ERROR_INVALID_PARAMETER;
  }
  iVar1 = memcpy_s(&__in_ms,0x18,pms,0x18);
  if (iVar1 != 0) {
    return SGX_ERROR_UNEXPECTED;
  }
  status = SGX_SUCCESS;
  _in_outptr = (void *)0x0;
  _in_ucptr = (void *)0x0;
  if ((__in_ms.ms_outptr != (void *)0x0) &&
     (iVar1 = sgx_is_outside_enclave(__in_ms.ms_outptr,0x10), iVar1 == 0)) {
    return SGX_ERROR_INVALID_PARAMETER;
  }
  if ((__in_ms.ms_ucptr != (void *)0x0) &&
     (iVar1 = sgx_is_outside_enclave(__in_ms.ms_ucptr,0x10), iVar1 == 0)) {
    return SGX_ERROR_INVALID_PARAMETER;
  }
  if (__in_ms.ms_outptr != (void *)0x0) {
    _in_outptr = dlmalloc(0x10);
    if (_in_outptr == (void *)0x0) {
      status = SGX_ERROR_OUT_OF_MEMORY;
      goto LAB_0010128c;
    }
    memset(_in_outptr,0,0x10);
  }
  if (__in_ms.ms_ucptr != (void *)0x0) {
    _in_ucptr = dlmalloc(0x10);
    if (_in_ucptr == (void *)0x0) {
      status = SGX_ERROR_OUT_OF_MEMORY;
      goto LAB_0010128c;
    }
    memset(_in_ucptr,0,0x10);
  }
  ecall_key_to_out2(_in_outptr,/*__in_ms.ms_i*/ 0,_in_ucptr);
  if ((_in_outptr == (void *)0x0) ||
     (iVar1 = memcpy_verw_s(__in_ms.ms_outptr,0x10,_in_outptr,0x10), iVar1 == 0)) {
    if ((_in_ucptr != (void *)0x0) &&
       (iVar1 = memcpy_verw_s(__in_ms.ms_ucptr,0x10,_in_ucptr,0x10), iVar1 != 0)) {
      status = SGX_ERROR_UNEXPECTED;
    }
  }
  else {
    status = SGX_ERROR_UNEXPECTED;
  }
LAB_0010128c:
  if (_in_outptr != (void *)0x0) {
    free(_in_outptr);
  }
  if (_in_ucptr != (void *)0x0) {
    free(_in_ucptr);
  }
  return status;
}
