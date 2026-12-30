package main

func acquire() int { return 1 }

func release(r int) {}

func releaseLater(r int) {
	release(r)
}

func main() {
	r := acquire()
	releaseLater(r)
}
