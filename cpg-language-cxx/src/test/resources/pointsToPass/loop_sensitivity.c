#include <stdio.h>

int loop_sensitivity() {
  int a = 0;
  int param = 0;
  while ( param < 7 ) {
    if (param > 7 ) {
      a = 1;
    } else {
      println("%d", a);
      a = 2;
    }
  }
  a = 3;
}
