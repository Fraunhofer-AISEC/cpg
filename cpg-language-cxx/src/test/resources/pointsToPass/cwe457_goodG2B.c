/* This test source is derived from the Juliet Test Suite (CWE-457:
 * Use of Uninitialized Variable, variant int_array_declare_no_init_63).
 * https://samate.nist.gov/SARD/test-suites/112 */

#include <stdio.h>

/* Stub for the Juliet printIntLine helper. */
void printIntLine(int lineNumber) { printf("%d\n", lineNumber); }

static void goodG2B()
{
    int * data;
    int dataUninitArray[10];
    data = dataUninitArray;
    /* FIX: Completely initialize data */
    {
        int i;
        for(i=0; i<10; i++)
        {
            data[i] = i;
        }
    }
    CWE457_Use_of_Uninitialized_Variable__int_array_declare_no_init_63b_goodG2BSink(&data);
}

void CWE457_Use_of_Uninitialized_Variable__int_array_declare_no_init_63b_goodG2BSink(int * * dataPtr)
{
    int * data = *dataPtr;
    /* POTENTIAL FLAW: Use data without initializing it */
    {
        int i;
        for(i=0; i<10; i++)
        {
            printIntLine(data[i]);
        }
    }
}
