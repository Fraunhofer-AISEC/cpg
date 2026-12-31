package main

type Conn struct{}

func (c *Conn) Close() {}

func dial() *Conn { return &Conn{} }

func closeSilent(c *Conn) {
	c.Close()
}

func main() {
	c := dial()
	closeSilent(c)
}
