/// Self-referential slice reassignment in a loop. The assigned-type propagation
/// around `data = &data[64..]` used to wrap the propagated type in one more
/// pointer layer per fixpoint lap, growing the chain without bound (issue #3111).
pub fn advance(mut data: &[u8]) {
    while data.len() >= 64 {
        data = &data[64..];
    }
}
