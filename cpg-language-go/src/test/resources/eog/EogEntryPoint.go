// Go source file exercising Tuple declarations (multiple return values).
package main

func multiReturn() (int, int) {
	return 1, 2
}

func useTuple() int {
	var a, b = multiReturn()
	return a + b
}
