package main

// bpTagData is untyped: it carries no explicit type, so it converts implicitly to any type it is
// representable in (https://go.dev/ref/spec#Constants). Its declaration only carries the default
// type of its initializer, int, which must not be used to reject the call below -- uint8 is
// narrower than int, but the constant's value (0x40) fits, and an untyped constant converts
// regardless of the default type its initializer would otherwise suggest.
const bpTagData = 0x40

func writeCountedTag(tag uint8, length uint64) int {
	return int(tag) + int(length)
}

func callWithUntypedConst() int {
	return writeCountedTag(bpTagData, 1)
}

func main() {
	callWithUntypedConst()
}
