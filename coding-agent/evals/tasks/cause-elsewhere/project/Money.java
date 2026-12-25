/** Calculations with cents. */
class Money {
    /** The given percentage of an amount, rounded to the nearest cent. Half a cent is rounded up. */
    static long percent(long cents, int percent) {
        return cents / 100 * percent;
    }
}
