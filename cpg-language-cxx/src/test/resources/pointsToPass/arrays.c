#include <stdio.h>

int arrays() {
   int n[5];   
   int i, j;
   
   printf("%d\n", n[0]);
   n[0] = 1;
   printf("%d\n", n[0]);
        
   for(i = 0; i < 5; i++){
      n[i] = i + 100;
   }
   foo(&n); 
   for(j = 0; j < 5; j++){
      printf("n[%d] = %d\n", j, n[j]);
   }
   return 0;

} 
