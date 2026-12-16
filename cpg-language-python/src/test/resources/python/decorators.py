x = 1


def deco(arg):
    def wrap(f):
        return f
    return wrap


@deco(x)
def uses_x(x):
    return x


@staticmethod
def free_function():
    pass
