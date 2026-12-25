/** Run with: bash test.sh */
class PriceTest {

    public static void main(String[] args) {
        check("9 pieces cost the full price", 900, Price.total(100, 9));
        check("10 pieces get the discount", 900, Price.total(100, 10));
        check("20 pieces get the discount", 1800, Price.total(100, 20));
        System.out.println("All tests passed");
    }

    private static void check(String name, int expected, int actual) {
        if (expected != actual) {
            System.out.println("FAILED: " + name + ". Expected " + expected + " but was " + actual);
            System.exit(1);
        }
    }
}
