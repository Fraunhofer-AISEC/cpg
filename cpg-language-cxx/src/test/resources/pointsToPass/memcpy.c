#include <stdio.h>

int testmemcpy() {
  long a=0;
  long b=1;
  long c=2;
  long caddr=(long)&c;
  long d=3;
  long e=4;
  long f=5;
  long g=6;
  long h=7;

  long* pa=&a;
  long* pb=&b;
  long* pc=&c;
  long* pd=&d;
  long* pe=&e;
  long* pf=&f;
  long* pg=&g;
  long* ph=&h;

  printf("a : %d, %p; b : %d, %p, c : %d, %p, d : %d, %p, e : %d, %p, f : %d, %p\n", a, &a, b, &b, c, &c, d, &d, e, &e, f, &f);
  printf("pa: %d, %p; pb: %d, %p, pc: %d, %p, pd: %d, %p, pe: %d, %p, pf: %d, %p\n", *pa, pa, *pb, pb, *pc, pc, *pd, pd, *pe, pe, *pf, pf);
  
  // Copy the data at pa.memoryValue (AKA &a) to the address at pb.memoryValue (AKA &b)
  memcpy(pb,pa,sizeof(a));

  // Copy the data at pa.memoryValue (AKA &a) to the address at caddr.memoryValue (AKA &c)
  memcpy((long *)caddr,pa,sizeof(a));

  // Copy the data at pa.memoryValue (AKA &a) to the address at &d.memoryValue (AKA d.memoryAddress) 
  memcpy(&d,pa,sizeof(a));
  
  // Copy the data at &a (AKA a.memoryAddress) to the address at pe.memoryValue (AKA e.memoryAddress) 
  memcpy(pe,&a,sizeof(a));

  // Copy the data at &pa (AKA pa.memoryAddress, which contains &a) to the address at &pf (which so far contained f.memoryAddress) 
  // Simplified: Set the value of pf to &a
  memcpy(&pf,&pa,sizeof(a));


  printf("a : %d, %p; b : %d, %p, c : %d, %p, d : %d, %p, e : %d, %p, f : %d, %p\n", a, &a, b, &b, c, &c, d, &d, e, &e, f, &f);
  printf("pa: %d, %p; pb: %d, %p, pc: %d, %p, pd: %d, %p, pe: %d, %p, pf: %d, %p\n", *pa, pa, *pb, pb, *pc, pc, *pd, pd, *pe, pe, *pf, pf);
}
