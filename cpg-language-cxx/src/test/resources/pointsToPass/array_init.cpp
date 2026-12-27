int n_global[5];

int arrays() {
   int n[5];
   return n[0];
}

int arrays_with_init() {
   int n[5] = {1, 2};
   return n[0];
}

int heap_array() {
   int* p = new int[5];
   return p[0];
}
