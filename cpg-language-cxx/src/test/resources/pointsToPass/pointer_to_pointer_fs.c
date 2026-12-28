#include <stdio.h>

void changepointer(int **p, int newint, int *newp) {
   *p = newp;
   **p = newint;
 //   *p = 3;
 //   **p = 4;
}

// Sample output: 
// p2p: 4adb5408, &p_oldval: 4adb5408, &p_newval: 4adb53f8, *p2p: 4adb5414, &oldval: 4adb5414, &newval: 4adb5404, **p2p: 1
// p2p: 4adb5408, &p_oldval: 4adb5408, &p_newval: 4adb53f8, *p2p: 4adb5404, &oldval: 4adb5414, &newval: 4adb5404, **p2p: 2
int testFunctionSummaries2() {
   int oldval = 1;                                                                                                                                    
   int* p_oldval = &oldval;
   int** p2p = &p_oldval;
   int newval = 2;
   int* p_newval = &newval;

   printf("p2p: %x, &p_oldval: %x, &p_newval: %x, *p2p: %x, &oldval: %x, &newval: %x, **p2p: %d\n", p2p, &p_oldval, &p_newval, *p2p, &oldval, &newval, **p2p);
   changepointer(p2p, newval, p_newval);
   printf("p2p: %x, &p_oldval: %x, &p_newval: %x, *p2p: %x, &oldval: %x, &newval: %x, **p2p: %d\n", p2p, &p_oldval, &p_newval, *p2p, &oldval, &newval, **p2p);
}
