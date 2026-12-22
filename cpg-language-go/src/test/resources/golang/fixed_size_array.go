package main

const N = 32

func main() {
	var buf [32]byte
	var named [N]byte
	ellipsis := [...]byte{1, 2, 3}
	_ = buf
	_ = named
	_ = ellipsis
}
