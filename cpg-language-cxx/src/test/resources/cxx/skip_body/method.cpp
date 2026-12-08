class Calculator {
public:
  int add(int a, int b);
  int twice(int a);
};

int Calculator::add(int a, int b) {
  int sum = a + b;
  return sum;
}

int Calculator::twice(int a) {
  return add(a, a);
}
