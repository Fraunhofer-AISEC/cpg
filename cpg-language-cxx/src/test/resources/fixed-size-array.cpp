const int N = 32;

void foo(char param[16], char slice[]) {
    char buf[32];
    int multi[2][3];
    char named[N];
    char arithmetic[2 * 16];
    char negated[-1];
    char casted[(int)4];
}

struct S {
    char field[8];
};
