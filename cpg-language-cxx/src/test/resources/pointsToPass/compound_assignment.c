#include <stdio.h>

int test_compound() {
  int i = 0;

  if ( 1 < 2 )
    i = 3;
  else
    i = 4;

  i += 5;

  printf("%d", i);

  i = i+(j=2);
}
