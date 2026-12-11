// Self-referential address-of reassignment in a loop: the assigned-type propagation
// around `p = &p` wraps the propagated type in one more pointer layer per fixpoint
// lap; the bound keeps the chain finite (issue #3111).
void f(int *p) {
    while (p) {
        p = &p;
    }
}
