#include <stdio.h>

int testUnaryOp() {
  int i = 1;
  
  if ( 1 == 1 ) {
    i = -i;
  }
  printf("%d\n", i);

  i++;

  printf("%d\n", i);
}
