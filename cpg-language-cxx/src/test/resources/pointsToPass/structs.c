#include <stdio.h>

typedef struct test {
  int a;
  int b;
} S;

int structs() {
  S s;
  S t;
  S* p=&s;

  s.a=1;
  s.b=2;
  printf("%d %d\n", s.a, s.b);

  printf("%d %d\n", p->a, p->b);
  p->a=3;
  p->b=4;

  printf("%d %d\n", p->a, p->b);
}
