package main

import "fmt"

type MyStruct struct{}

type MyInterface interface {
	MyFunc()
}

func (MyStruct) MyFunc() {}

func main() {
	var f MyInterface = MyStruct{}
	var s = f.(MyStruct)

	fmt.Printf("%+v", s)

	var _ = MyInterface(s)
	var _ = interface{}(s)
	var _ = any(s)

	switch v := f.(type) {
	case MyStruct:
		var s2 = v
		fmt.Printf("%+v", s2)
	case *MyStruct:
		var p2 = v
		fmt.Printf("%+v", p2)
	default:
		var v2 = v
		fmt.Printf("%+v", v2)
	}

	typeSwitchNoBinding(f)
}

// A type switch is not required to bind the value: `switch f.(type)` is a guard without an
// assignment, as opposed to `switch v := f.(type)`.
func typeSwitchNoBinding(f MyInterface) {
	switch f.(type) {
	case MyStruct:
		fmt.Printf("is a MyStruct")
	default:
		fmt.Printf("something else")
	}
}

type myStruct struct{}

var test = (*myStruct)(nil)

// A conversion to a pointer-to-array type, as in `(*[4]byte)(p)`. Syntactically this is
// indistinguishable from dereferencing a value and calling it; the frontend tells them apart by
// treating an array-type literal operand as a conversion.
var arrTest = (*[4]byte)(nil)
