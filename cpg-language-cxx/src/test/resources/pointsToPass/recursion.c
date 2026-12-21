#include <stdio.h>

void rec_inc(int* p) {
  *p=*p+1;
  if (*p < 10) {
    rec_inc(p);
  }
} 
 
int recursion() {
  int i=0;
  int* p=&i;
 
  printf("%d\n", i);
  rec_inc(p);
  printf("%d\n", i);
}
