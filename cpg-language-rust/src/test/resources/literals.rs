fn main() {
    // Character literals
    let ch1 = 'a';
    let ch2 = 'Z';
    let ch3 = '0';
    let ch_special = '\n';

    // String literals
    let s1 = "Hello, World!";
    let s2 = "Rust";
    let s_empty = "";

    // Integer literals
    let i1 = 42;
    let i2 = 1_000_000;
    let i3 = 0xFF;
    let i4 = 0o77;
    let i5 = 0b1010;

    // Floating point literals
    let f1 = 3.14;
    let f2 = 1.0;
    let f3 = 2.5e10;
    let f4 = 2e-10;
    let f5 = 1_000_000_000.0;

    // Boolean literals
    let b1 = true;
    let b2 = false;

    // Byte literals
    let byte1 = b'A';
    let byte2 = b'0';

    // Byte string literals
    let bytes = b"hello";

    // CString literal
    let cstring = c"hello";

    println!("{} {} {} {}", ch1, s1, i1, f1);
}

fn literal_in_expression() {
    let result = 10 + 20 * 2;
    let string = "computed: ".to_string() + &result.to_string();
    let boolean_check = true && false;

    println!("{} {}", result, string);
}

fn float_literals_with_inline_suffix() {
    // A float literal can be a decimal integer part followed directly by the
    // f32/f64 suffix, without a decimal point.
    let inline_f32 = 10f32;
    let inline_f64 = 10f64;
    let separated_f64 = 1_000f64;
    let zero_f64 = 0f64;
    let underscore_f32 = 1_f32;

    // rustc rejects uppercase float suffixes, but librustast still emits such tokens
    // (as INT_NUMBER_L or FLOAT_NUMBER_L); parsing them without crashing is required
    // for error tolerance.
    let upper_int_f32 = 10F32;
    let upper_f32 = 1.0F32;
    let lower_f32 = 2.5f32;

    // These hex literals merely end in "f32" and must stay integer literals.
    let hex_f32_guard = 0x1f32;
    let hex_guard = 0xf32;

    // A valid hex integer whose digits merely end in "f32" (the reference's own
    // example of this shape: 0x01_f32 = 7986). It must stay an integer literal.
    let hex_looks_like_float = 0xFF_f32;

    // The real-world shapes from the crash report.
    let pow_receiver = 10f32.powf(2.0);
    let repeated = [0f32; 8];
}

