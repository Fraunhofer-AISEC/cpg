#include <stdio.h>

void sub(int* p) {
  *p=*p-2;
}

void outer_sub(int* p) {
  sub(p);
}

int testShortFS2() {
  int i=5;
  int* p=&i;

  printf("%d\n", *p);
  sub(p);
  printf("%d\n", *p);
}
