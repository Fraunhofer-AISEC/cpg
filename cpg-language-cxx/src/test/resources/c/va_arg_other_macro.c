// Expands to the same shape as __builtin_va_arg, but is a different macro: not a va_arg.
#define DEREF(p) (*(__typeof__(int) *)(p))

int deref(void *p) {
  int v = DEREF(p);
  return v;
}
