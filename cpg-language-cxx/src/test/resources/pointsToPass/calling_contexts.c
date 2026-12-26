#include <stdio.h>

int inc(int i) {                                                                  
  i=i+1;
  return i;       
}  

void incp(int* p) {
  *p=*p+1;//(*p)++;
}

int testCallingContexts() {
    int i=0;
    int j=1;
    int* p=&j;

    i=inc(i);

    printf("%d\n", i);

    i=inc(i);

    incp(p);

    printf("%d %d\n", j, *p);
  
    incp(p);

    j = 2;

    printf("%d %d\n", j, *p);

}
