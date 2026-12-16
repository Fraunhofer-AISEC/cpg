int pruned(int a, int b) {
  int sum = a + b;
  return sum;
}

int kept(int x) {
  return pruned(x, 1);
}
