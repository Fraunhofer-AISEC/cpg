// `gen` is a reserved keyword in edition 2024 (rust-lang RFC 3513), but a perfectly valid
// identifier in earlier editions. librustast parses every file as edition 2024,
// so these functions only partially parse; the frontend must degrade the
// unparsable parts to ProblemExpression nodes instead of crashing (#3133).
fn for_gen(v: Vec<(i32, i32)>) {
    for (gen, x) in v {
        let _ = (gen, x);
    }
}

fn if_gen() {
    let gen = 1;
    if gen > 0 {
        let _ = gen;
    }
}

fn while_gen() {
    let gen = 1;
    while gen > 0 {
        let _ = gen;
    }
}

fn prefix_gen() {
    let gen = true;
    let y = !gen;
}
