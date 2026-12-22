package asn1

// ObjectIdentifier in the "standard" package.
type ObjectIdentifier []int

func (oi ObjectIdentifier) String() string { return stdString() }

func stdString() string { return "std" }

// label has the same name as fork/asn1's label -- an unqualified reference to it from within this
// package must resolve to this declaration, not the fork's, even though a plain lookup by name
// finds both.
func label() string { return "std-label" }

func describe() string { return label() }
