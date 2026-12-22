#include <stdlib.h>

typedef struct {
    int *data;
} Box;

/* ---------- Scenario A (BUG): return the struct ---------- */
Box *make_box_a(void) {
    Box *b = (Box *)malloc(sizeof(Box));
    b->data = (int *)malloc(sizeof(int));  /* SOURCE A */
    return b;                              /* struct returned */
}
int read_box_a(Box *b) {
    return b->data[0];                     /* SINK A */
}
int scenario_a(void) {
    Box *b = make_box_a();
    return read_box_a(b);
}

/* ---------- Scenario B (ok): return the pointer directly ---------- */
int *make_data_b(void) {
    int *p = (int *)malloc(sizeof(int));   /* SOURCE B */
    return p;                             /* pointer returned directly */
}
int read_data_b(int *p) {
    return p[0];                           /* SINK B */
}
int scenario_b(void) {
    int *p = make_data_b();
    return read_data_b(p);
}

/* ---------- Scenario C (ok): write into a field of a passed-in struct ---------- */
void fill_box_c(Box *b) {
    b->data = (int *)malloc(sizeof(int));  /* SOURCE C */
}
int read_box_c(Box *b) {
    return b->data[0];                     /* SINK C */
}
int scenario_c(void) {
    Box *b = (Box *)malloc(sizeof(Box));
    fill_box_c(b);
    return read_box_c(b);
}

int main(void) {
    return scenario_a() + scenario_b() + scenario_c();
}
