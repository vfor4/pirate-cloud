/** Loyal customers pay less. */
class Discount {
    static long forCustomer(int years, long amount) {
        int percent = years >= 5 ? 10 : years >= 2 ? 5 : 0;
        return Money.percent(amount, percent);
    }
}
