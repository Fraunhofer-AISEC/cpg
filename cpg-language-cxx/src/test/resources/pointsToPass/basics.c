#include <stdio.h>

int basics() {
  int i=0;
  int j=1;
  int* a=&i;
  int* b=a;
  printf("%d\n", i);
  i=2;
  printf("%d\n", i);
  i = i + 1;
  printf("%d\n", *a);
  i++;
  printf("%d\n", *a);
  a=&j;
  printf("%d\n", *a);
  *a=3;
  printf("%d\n", *b);
}
