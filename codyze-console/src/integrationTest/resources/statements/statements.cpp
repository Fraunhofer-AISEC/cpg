int f();
int g();
static int global = f();

int h(int x, int y = g()) {
    int a = x + 1, b = y;
    for (int i = 0; i < a; i++) {
        b += i;
    }
    if (a > b)
        a = b;
    try {
        a = f();
    } catch (int e) {
        a = e;
    }
    return a;
}
