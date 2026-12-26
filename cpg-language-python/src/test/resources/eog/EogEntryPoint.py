# Python source file exercising AST constructs whose startingPrevEOG / exitNextEOG
# methods were renamed (getStartingPrevEOG -> startingPrevEOG, getExitNextEOG -> exitNextEOG).
# Covers Python-specific constructs: Delete, Tuple, Comprehension, CollectionComprehension,
# KeyValue, InitializerList.

def test_delete():
    x = 1
    del x


def test_tuple():
    a, b = 1, 2
    return a + b


def test_list_comprehension():
    return [x for x in range(10)]


def test_set_comprehension():
    return {x for x in range(10)}


def test_dict_comprehension():
    return {k: v for k, v in enumerate(range(10))}


def test_dict_literal():
    return {"key": "value"}


def test_initializer_list():
    x = [1, 2, 3]
    return x[0]
