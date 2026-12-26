#include <stdio.h>

int very_inner_func(int* p_very_inner){ 
  *p_very_inner = *p_very_inner + 1;
}

int inner_func(int* p_inner){ 
  very_inner_func(p_inner);
}

int outer_func(int* p_outer){
  inner_func(p_outer);
}

int teststackedcallingcontexts() {
  int i=0;
  int* p=&i;

  outer_func(p);

  printf("%d %d\n", i, *p);
}
