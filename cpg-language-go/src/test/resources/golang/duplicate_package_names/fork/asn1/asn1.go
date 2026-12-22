package asn1

// ObjectIdentifier in a *fork* -- same package name, different import path.
type ObjectIdentifier []int

func (oi ObjectIdentifier) String() string { return forkString() }

func forkString() string { return "fork" }

// label has the same name as encoding/asn1's label -- see the comment there.
func label() string { return "fork-label" }

func describe() string { return label() }
