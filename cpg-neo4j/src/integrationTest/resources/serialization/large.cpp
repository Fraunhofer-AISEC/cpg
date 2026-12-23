#include <cstdlib>
#include <cstdio>
#include <cstring>
#include <string>

typedef int Int32;
typedef unsigned long UInt64;
typedef struct {
    int x;
    int y;
} Point;

typedef Point* PointPtr;
typedef int (*Comparator)(int, int);

struct List {
    struct List* next;
    int value;
};

class Shape {
public:
    Shape() : area(0) {}
    virtual ~Shape() {}
    virtual int getArea() { return area; }
protected:
    int area;
};

class Circle : public Shape {
public:
    Circle(int r) : radius(r) { area = 3 * r * r; }
    int getArea() override { return area; }
private:
    int radius;
};

class Rectangle : public Shape {
public:
    Rectangle(int w, int h) : width(w), height(h) { area = w * h; }
    int getArea() override { return area; }
private:
    int width;
    int height;
};

enum Color { RED, GREEN, BLUE };

template<typename T>
T maxValue(T a, T b) {
    return (a > b) ? a : b;
}

int factorial(int n) {
    if (n <= 1) return 1;
    return n * factorial(n - 1);
}

int fibonacci(int n) {
    if (n <= 1) return n;
    return fibonacci(n - 1) + fibonacci(n - 2);
}

struct List* createList(int values[], int count) {
    struct List* head = nullptr;
    for (int i = 0; i < count; i++) {
        struct List* node = (struct List*)malloc(sizeof(struct List));
        node->value = values[i];
        node->next = head;
        head = node;
    }
    return head;
}

void freeList(struct List* head) {
    while (head != nullptr) {
        struct List* next = head->next;
        free(head);
        head = next;
    }
}

int sumList(struct List* head) {
    int sum = 0;
    struct List* current = head;
    while (current != nullptr) {
        sum += current->value;
        current = current->next;
    }
    return sum;
}

void processShape(Shape* s) {
    int area = s->getArea();
    if (area > 100) {
        printf("Large shape: %d\n", area);
    } else if (area > 50) {
        printf("Medium shape: %d\n", area);
    } else {
        printf("Small shape: %d\n", area);
    }
}

void swap(int* a, int* b) {
    int temp = *a;
    *a = *b;
    *b = temp;
}

void bubbleSort(int arr[], int n) {
    for (int i = 0; i < n - 1; i++) {
        for (int j = 0; j < n - i - 1; j++) {
            if (arr[j] > arr[j + 1]) {
                swap(&arr[j], &arr[j + 1]);
            }
        }
    }
}

int main() {
    int values[] = {5, 3, 8, 1, 9, 2, 7, 4, 6, 0};
    int count = 10;

    struct List* list = createList(values, count);
    int sum = sumList(list);
    printf("Sum: %d\n", sum);
    freeList(list);

    Shape* shapes[] = {
        new Circle(5),
        new Rectangle(4, 5),
        new Circle(10),
    };

    for (int i = 0; i < 3; i++) {
        processShape(shapes[i]);
    }

    for (int i = 0; i < 3; i++) {
        delete shapes[i];
    }

    bubbleSort(values, count);

    printf("Sorted: ");
    for (int i = 0; i < count; i++) {
        printf("%d ", values[i]);
    }
    printf("\n");

    int fact = factorial(5);
    printf("Factorial(5) = %d\n", fact);

    int fib = fibonacci(10);
    printf("Fibonacci(10) = %d\n", fib);

    int maxVal = maxValue(3, 7);
    printf("Max(3, 7) = %d\n", maxVal);

    Int32 counter = 0;
    Point p;
    p.x = 10;
    p.y = 20;
    PointPtr pp = &p;
    counter = pp->x + pp->y;

    Color c = GREEN;
    switch (c) {
        case RED: printf("Red\n"); break;
        case GREEN: printf("Green\n"); break;
        case BLUE: printf("Blue\n"); break;
    }

    char* str = (char*)malloc(100);
    strcpy(str, "Hello, World!");
    printf("%s\n", str);
    free(str);

    std::string cppstr = "C++ string";
    printf("Length: %zu\n", cppstr.length());

    return 0;
}
