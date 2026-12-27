// A dereference of a cast to a typedef: the type is no simple type specifier, so no va_arg.
typedef int myint;

int deref(void *p) {
  myint v = *(myint *)p;
  return v;
}
