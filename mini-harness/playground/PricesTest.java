class PricesTest {
    public static void main(String[] args) {
        check(180, Prices.discounted(200, 10));
        check(50, Prices.discounted(100, 50));
        System.out.println("All tests passed");
    }

    static void check(int expected, int actual) {
        if (expected != actual) throw new AssertionError("expected " + expected + " but got " + actual);
    }
}
