/** The price of an order, in cents. */
class Price {

    private static final int BULK_QUANTITY = 10;

    /** Orders of 10 or more pieces get 10 percent off. */
    static int total(int unitPrice, int quantity) {
        int total = unitPrice * quantity;
        if (quantity > BULK_QUANTITY) {
            total = total * 90 / 100;
        }
        return total;
    }
}
