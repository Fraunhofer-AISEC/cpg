class Foo:
    def __init__(self, x):
        self.x = x

    @classmethod
    def from_value(cls, v):
        return cls(v)

    @classmethod
    def make(klass):
        return klass()

    def call_self(self):
        return self()
