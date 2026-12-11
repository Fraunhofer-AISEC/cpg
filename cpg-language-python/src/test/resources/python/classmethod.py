class Other:
    pass


class Foo:
    def __init__(self, x):
        self.x = x

    @classmethod
    def from_value(cls, v):
        return cls(v)

    @classmethod
    def make(klass):
        return klass()

    @classmethod
    def call_other(cls, v):
        return cls.from_value(v)

    def call_self(self):
        return self()

    @classmethod
    def reassign_cls(cls):
        cls = Other
        return cls()
